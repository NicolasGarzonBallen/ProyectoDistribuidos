"""Piezas compartidas del data lake: esquema, rutas, politica de limpieza y cliente del bucket.

Estructura de carpetas bajo --root:
    raw/        JSON Lines tal como llegan del middleware (TEMPORAL: traen cuerpos sin limpiar; NUNCA se sube)
    processed/  solo con --keep-processed (practica): RAW ya procesado
    lake/       Parquet limpio: lake/year=AAAA/month=MM/day=DD/service=<servicio>/part-*.parquet
"""
from __future__ import annotations

import hashlib
import json
import os
import re
from datetime import datetime, timezone
from pathlib import Path

import pyarrow as pa

try:  # la consola de Windows no es UTF-8 por defecto
    import sys
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:  # noqa: BLE001
    pass

HERE = Path(__file__).resolve().parent

# Columnas de cada archivo Parquet. year/month/day/service NO van dentro del archivo: estan en la ruta
# (particionado tipo Hive) y DuckDB las agrega al leer con hive_partitioning=true.
SCHEMA = pa.schema([
    ("ts", pa.timestamp("ms", tz="UTC")),
    ("instance", pa.string()),
    ("trace_id", pa.string()),
    ("method", pa.string()),
    ("path", pa.string()),
    ("route", pa.string()),          # path con los ids reemplazados por {id}: agrupa /api/estudiantes/7 y /8
    ("query", pa.string()),
    ("status", pa.int16()),
    ("latency_ms", pa.int32()),
    ("user_hash", pa.string()),      # hash del usuario; el id original no se guarda
    ("role", pa.string()),
    ("idempotency_key", pa.string()),
    ("error_type", pa.string()),
    ("body_kind", pa.string()),      # json | vacio | binario | no-json | sin-politica | omitido
    ("request_body", pa.string()),   # JSON con SOLO los campos permitidos por la politica
])

REQUIRED = ("ts", "service", "method", "path", "status")
SERVICES = {"gateway", "auth", "estudiantes", "materias", "inscripciones"}
_ID_SEGMENT = re.compile(r"/(\d+|[0-9a-fA-F-]{32,36})(?=/|$)")


def dirs(root: str | Path) -> dict[str, Path]:
    r = Path(root)
    d = {"root": r, "raw": r / "raw", "processed": r / "processed", "lake": r / "lake"}
    for k in ("raw", "lake"):
        d[k].mkdir(parents=True, exist_ok=True)
    return d


def route_of(path: str) -> str:
    return _ID_SEGMENT.sub("/{id}", path or "")


def parse_ts(value) -> datetime:
    """ISO 8601 (con Z u offset) -> datetime UTC. Lanza ValueError si no es valida."""
    if not isinstance(value, str) or len(value) < 19:
        raise ValueError("ts invalido")
    dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if dt.tzinfo is None:
        raise ValueError("ts sin zona horaria")
    return dt.astimezone(timezone.utc)


def partition_dir(lake: Path, ts: datetime, service: str) -> Path:
    return lake / f"year={ts.year:04d}" / f"month={ts.month:02d}" / f"day={ts.day:02d}" / f"service={service}"


def user_hash(user_id, salt: str) -> str | None:
    if user_id in (None, "", "-"):
        return None
    return hashlib.sha256((salt + "|" + str(user_id)).encode("utf-8")).hexdigest()[:16]


def default_salt() -> str:
    # En la nube la sal va en un secreto (DATALAKE_HASH_SALT). Sin ella el hash sigue siendo
    # irreversible en la practica, pero cualquiera con el codigo podria comparar ids conocidos.
    return os.getenv("DATALAKE_HASH_SALT", "uptc-sd-grupo4")


# ------------------------------------------------------------------ politica de cuerpos

class RedactionPolicy:
    """Aplica redaction_policy.json: solo los campos permitidos por endpoint; nunca los prohibidos."""

    def __init__(self, path: str | Path | None = None):
        data = json.loads(Path(path or HERE / "redaction_policy.json").read_text(encoding="utf-8"))
        self.never = {k.lower() for k in data["nunca"]}
        self.allowed: dict[tuple[str, re.Pattern], list[str]] = {}
        for key, fields in data["permitidos"].items():
            method, route = key.split(" ", 1)
            pattern = re.compile("^" + re.escape(route).replace(r"\{id\}", r"\{id\}") + "$")
            self.allowed[(method.upper(), pattern)] = [f for f in fields if f.lower() not in self.never]
        self.no_body = [re.compile(p) for p in data.get("sin_cuerpo", [])]

    def fields_for(self, method: str, route: str):
        for (m, pattern), fields in self.allowed.items():
            if m == method and pattern.match(route):
                return fields
        return None

    def clean(self, method: str, route: str, body) -> tuple[str, str | None]:
        """Devuelve (body_kind, request_body JSON limpio o None)."""
        if any(p.search(route) for p in self.no_body):
            return "omitido", None
        if body is None or body == "":
            return "vacio", None
        if isinstance(body, str):
            return ("binario" if "binario" in body else "no-json"), None
        fields = self.fields_for(method, route)
        if fields is None:
            return "sin-politica", None       # lo seguro: si el endpoint no esta en la politica, no se guarda nada
        if not isinstance(body, dict):
            return "json", None
        kept = {f: body[f] for f in fields if f in body and not isinstance(body[f], (dict, list))}
        return "json", json.dumps(kept, ensure_ascii=False, separators=(",", ":")) if kept else None


# ------------------------------------------------------------------ bucket (API S3)

def s3_client(cloud: str, endpoint: str | None = None):
    """IBM Cloud Object Storage, AWS S3 o cualquier S3 compatible (local: SeaweedFS).

    Variables de entorno:
      ibm : COS_ENDPOINT (por defecto us-south publico), COS_ACCESS_KEY, COS_SECRET_KEY  (llave HMAC)
      aws : AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_DEFAULT_REGION
      s3  : S3_ENDPOINT, S3_ACCESS_KEY, S3_SECRET_KEY
    """
    import boto3
    from botocore.config import Config
    cfg = Config(s3={"addressing_style": "path"}, retries={"max_attempts": 5, "mode": "standard"},
                 connect_timeout=5, read_timeout=60)
    if cloud == "ibm":
        return boto3.client("s3", endpoint_url=endpoint or os.getenv("COS_ENDPOINT", "https://s3.us-south.cloud-object-storage.appdomain.cloud"),
                            aws_access_key_id=_env("COS_ACCESS_KEY"), aws_secret_access_key=_env("COS_SECRET_KEY"),
                            region_name=os.getenv("COS_REGION", "us-south"), config=cfg)
    if cloud == "aws":
        return boto3.client("s3", config=cfg)
    if cloud == "s3":
        return boto3.client("s3", endpoint_url=endpoint or _env("S3_ENDPOINT"), aws_access_key_id=_env("S3_ACCESS_KEY"),
                            aws_secret_access_key=_env("S3_SECRET_KEY"), region_name="us-south", config=cfg)
    raise SystemExit(f"--cloud {cloud} no soportado en este proyecto (use ibm, aws o s3)")


def _env(name: str) -> str:
    v = os.getenv(name)
    if not v:
        raise SystemExit(f"Falta la variable de entorno {name}")
    return v


def list_keys(client, bucket: str, prefix: str) -> dict[str, int]:
    out, token = {}, None
    while True:
        kw = {"Bucket": bucket, "Prefix": prefix}
        if token:
            kw["ContinuationToken"] = token
        r = client.list_objects_v2(**kw)
        for o in r.get("Contents", []):
            out[o["Key"]] = o["Size"]
        if not r.get("IsTruncated"):
            return out
        token = r["NextContinuationToken"]


def human(n: float) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024 or unit == "GB":
            return f"{n:.1f} {unit}"
        n /= 1024
    return f"{n:.1f} GB"
