"""Recolector: raw/*.jsonl (lineas del middleware) -> Parquet limpio particionado.

    python collector.py --root datalake [--chunk-rows 50000] [--keep-processed]

Por cada linea:
  1. Valida: JSON, campos obligatorios (ts, service, method, path, status), ts ISO 8601 con zona.
  2. Limpia: el cuerpo pasa por redaction_policy.json (solo campos permitidos, nunca los prohibidos);
     user_id se reemplaza por un hash; los archivos binarios quedan solo marcados.
  3. Escribe en lake/year=/month=/day=/service=/part-<id>.parquet (horas en UTC).
Las lineas invalidas se cuentan pero NO se copian a ningun lado (podrian traer datos sin limpiar).
Al terminar, el RAW se elimina (con --keep-processed se mueve a processed/: solo para la practica).
"""
from __future__ import annotations

import argparse
import json
import shutil
import uuid
from collections import defaultdict
from pathlib import Path

import pyarrow as pa
import pyarrow.parquet as pq

from common import SCHEMA, REQUIRED, RedactionPolicy, default_salt, dirs, parse_ts, partition_dir, route_of, user_hash

COLUMNS = [f.name for f in SCHEMA]


class Collector:
    def __init__(self, root, chunk_rows: int = 50_000, salt: str | None = None, policy: str | None = None):
        self.d = dirs(root)
        self.chunk_rows = chunk_rows
        self.salt = salt or default_salt()
        self.policy = RedactionPolicy(policy)
        self.buffers: dict[Path, dict[str, list]] = defaultdict(lambda: {c: [] for c in COLUMNS})
        self.stats = {"archivos": 0, "lineas": 0, "validas": 0, "invalidas": 0, "parquet_escritos": 0, "motivos": defaultdict(int)}
        self.touched: set[Path] = set()

    def run(self, keep_processed: bool = False) -> dict:
        files = sorted(p for p in self.d["raw"].glob("*.jsonl"))
        for f in files:
            with f.open(encoding="utf-8") as fh:
                for line in fh:
                    self._line(line)
            self.stats["archivos"] += 1
            self._flush_all(only_full=True)
            if keep_processed:
                self.d["processed"].mkdir(exist_ok=True)
                shutil.move(str(f), self.d["processed"] / f.name)
            else:
                f.unlink()   # el RAW trae cuerpos sin limpiar: se elimina apenas se procesa
        self._flush_all(only_full=False)
        self.stats["motivos"] = dict(self.stats["motivos"])
        self.stats["particiones_tocadas"] = sorted(str(p.relative_to(self.d["lake"])).replace("\\", "/") for p in self.touched)
        return self.stats

    def _line(self, line: str):
        line = line.strip()
        if not line:
            return
        self.stats["lineas"] += 1
        try:
            e = json.loads(line)
            if not isinstance(e, dict):
                raise ValueError("no es un objeto")
            for k in REQUIRED:
                if e.get(k) in (None, ""):
                    raise ValueError(f"falta {k}")
            ts = parse_ts(e["ts"])
            service = str(e["service"]).strip().lower()
            if not service.replace("-", "").isalnum():
                raise ValueError("service invalido")
            method = str(e["method"]).upper()
            status = int(e["status"])
            path = str(e["path"]).split("?")[0]
        except Exception as ex:   # noqa: BLE001
            self.stats["invalidas"] += 1
            self.stats["motivos"][str(ex)[:40]] += 1
            return
        route = route_of(path)
        kind, body = self.policy.clean(method, route, e.get("request_body"))
        part = partition_dir(self.d["lake"], ts, service)
        b = self.buffers[part]
        b["ts"].append(ts)
        b["instance"].append(_s(e.get("instance")))
        b["trace_id"].append(_s(e.get("trace_id")))
        b["method"].append(method)
        b["path"].append(path)
        b["route"].append(route)
        b["query"].append(_s(e.get("query")))
        b["status"].append(status)
        b["latency_ms"].append(_int(e.get("latency_ms")))
        b["user_hash"].append(user_hash(e.get("user_id"), self.salt))
        b["role"].append(_s(e.get("role")))
        b["idempotency_key"].append(_s(e.get("idempotency_key")))
        b["error_type"].append(_s(e.get("error_type")))
        b["body_kind"].append(kind)
        b["request_body"].append(body)
        self.stats["validas"] += 1
        if len(b["ts"]) >= self.chunk_rows:
            self._flush(part)

    def _flush_all(self, only_full: bool):
        for part in list(self.buffers):
            if not only_full or len(self.buffers[part]["ts"]) >= self.chunk_rows:
                self._flush(part)

    def _flush(self, part: Path):
        b = self.buffers.pop(part)
        if not b["ts"]:
            return
        part.mkdir(parents=True, exist_ok=True)
        table = pa.Table.from_pydict(b, schema=SCHEMA)
        pq.write_table(table, part / f"part-{uuid.uuid4().hex[:12]}.parquet", compression="zstd")
        self.stats["parquet_escritos"] += 1
        self.touched.add(part)


def _s(v):
    return None if v is None or v == "" else str(v)


def _int(v):
    try:
        return int(v)
    except (TypeError, ValueError):
        return None


def main():
    ap = argparse.ArgumentParser(description="JSONL del middleware -> Parquet limpio particionado")
    ap.add_argument("--root", default="datalake")
    ap.add_argument("--chunk-rows", type=int, default=50_000, help="filas maximas por archivo Parquet")
    ap.add_argument("--keep-processed", action="store_true", help="solo practica: mueve el RAW a processed/ en vez de borrarlo")
    ap.add_argument("--policy", default=None, help="ruta a redaction_policy.json")
    a = ap.parse_args()
    s = Collector(a.root, a.chunk_rows, policy=a.policy).run(a.keep_processed)
    print(f"Archivos RAW procesados: {s['archivos']} · lineas {s['lineas']} · validas {s['validas']} · invalidas {s['invalidas']}")
    if s["motivos"]:
        print("  motivos de rechazo:", s["motivos"])
    print(f"Parquet escritos: {s['parquet_escritos']} en {len(s['particiones_tocadas'])} particiones")


if __name__ == "__main__":
    main()
