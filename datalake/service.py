"""Recolector del data lake como servicio (app privada en Code Engine / contenedor en docker-compose).

Por que un servicio: en Code Engine las apps no comparten disco, asi que los modulos no pueden escribir
en una carpeta que el recolector vea. Cada modulo envia sus lineas a POST /ingest; el recolector las
guarda en SU raw/ local (que nunca sale del contenedor) y periodicamente:
  - cada COLLECT_SECONDS (60):  collector.py  -> Parquet limpio en lake/
  - cada UPLOAD_SECONDS (300):  upload.py --prune de las particiones tocadas -> bucket
  - una vez al dia (00:10 UTC): compact.py de los dias cerrados + upload.py --prune
Al arrancar baja del bucket las particiones recientes (download.py): el disco del contenedor es
efimero y asi compactar y --prune nunca borran del bucket algo que no se tiene localmente.

Consultas (las llama el Gateway en /api/datalake/**, solo ADMIN):
  GET  /api/estado                      raw pendiente, lago, ultimas corridas
  GET  /api/particiones?prefijo=...     arbol year=/month=/day=/service= y archivos
  GET  /api/consulta/q1..q9             consultas de queries.py
  GET  /api/traza/<trace_id|auto>       recorrido de una peticion
  POST /api/procesar                    recolectar y subir ya
  POST /api/compactar                   compactar los dias cerrados y subir
"""
from __future__ import annotations

import json
import os
import threading
import time
import traceback
import uuid
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import queries
from collector import Collector
from common import dirs, s3_client
from compact import compact
from download import download
from report import report
from upload import upload

ROOT = os.getenv("DATALAKE_ROOT", "/data")
PORT = int(os.getenv("PORT", "8090"))
TOKEN = os.getenv("DATALAKE_INGEST_TOKEN", "")
CLOUD = os.getenv("DATALAKE_CLOUD", "ibm")            # ibm | s3 (local) | aws
BUCKET = os.getenv("DATALAKE_BUCKET", "")
COLLECT_SECONDS = int(os.getenv("COLLECT_SECONDS", "60"))
UPLOAD_SECONDS = int(os.getenv("UPLOAD_SECONDS", "300"))
HYDRATE_DAYS = int(os.getenv("HYDRATE_DAYS", "30"))

D = dirs(ROOT)
LOCK = threading.RLock()
STATE = {"inicio": datetime.now(timezone.utc).isoformat(), "lineas_recibidas": 0, "lotes_recibidos": 0,
         "ultima_recoleccion": None, "ultima_subida": None, "ultima_compactacion": None, "ultimo_error": None,
         "bucket": BUCKET or None, "pendientes_subir": []}


def bucket_client():
    return s3_client(CLOUD) if BUCKET else None


def log(msg: str):
    print(f"{datetime.now(timezone.utc):%Y-%m-%dT%H:%M:%SZ} [recolector] {msg}", flush=True)


# ------------------------------------------------------------------ trabajos periodicos

def collect_now() -> dict:
    with LOCK:
        s = Collector(ROOT).run()
        STATE["ultima_recoleccion"] = {"cuando": datetime.now(timezone.utc).isoformat(), **{k: s[k] for k in ("archivos", "validas", "invalidas", "parquet_escritos")}}
        pend = set(STATE["pendientes_subir"]) | set(s["particiones_tocadas"])
        STATE["pendientes_subir"] = sorted(pend)
        if s["lineas"]:
            log(f"recoleccion: {s['validas']} lineas validas, {s['invalidas']} invalidas, {s['parquet_escritos']} Parquet")
        return s


def upload_now(partitions=None) -> dict | None:
    if not BUCKET:
        return None
    with LOCK:
        parts = partitions if partitions is not None else STATE["pendientes_subir"]
        if not parts:
            return {"subidos": 0}
        s = upload(ROOT, CLOUD, BUCKET, prune=True, partitions=list(parts), client=bucket_client(), verbose=False)
        STATE["pendientes_subir"] = [p for p in STATE["pendientes_subir"] if p not in parts]
        STATE["ultima_subida"] = {"cuando": datetime.now(timezone.utc).isoformat(), **s}
        STATE["ultimo_error"] = None   # la subida funciono: el error anterior ya no aplica
        log(f"subida: {s['subidos']} archivos, {s['borrados_remoto']} borrados por --prune")
        return s


def compact_now() -> dict:
    with LOCK:
        collect_now()
        s = compact(ROOT, verbose=False)
        STATE["ultima_compactacion"] = {"cuando": datetime.now(timezone.utc).isoformat(), **{k: s[k] for k in ("particiones", "archivos_antes", "archivos_despues")}}
        if s["tocadas"]:
            upload_now(s["tocadas"])
        upload_now()
        log(f"compactacion: {s['archivos_antes']} archivos -> {s['archivos_despues']} en {s['particiones']} particiones")
        return s


def loop():
    last_upload = time.time()
    last_compact_day = None
    while True:
        time.sleep(COLLECT_SECONDS)
        try:
            collect_now()
            if time.time() - last_upload >= UPLOAD_SECONDS:
                upload_now()
                last_upload = time.time()
            now = datetime.now(timezone.utc)
            if now.hour == 0 and now.minute >= 10 and last_compact_day != now.date():
                compact_now()
                last_compact_day = now.date()
        except Exception as e:  # noqa: BLE001
            STATE["ultimo_error"] = f"{type(e).__name__}: {e}"
            log("error en el ciclo: " + traceback.format_exc(limit=2))


def hydrate():
    if not BUCKET:
        log("sin DATALAKE_BUCKET: el lago solo queda en el disco local")
        return
    for intento in range(1, 6):
        try:
            s = download(ROOT, CLOUD, BUCKET, days=HYDRATE_DAYS, client=bucket_client(), verbose=False)
            log(f"copia local recuperada del bucket {BUCKET}: {s['bajados']} archivos")
            return
        except Exception as e:  # noqa: BLE001
            STATE["ultimo_error"] = f"hidratacion: {e}"
            log(f"no se pudo leer el bucket (intento {intento}/5): {e}")
            time.sleep(10)


# ------------------------------------------------------------------ HTTP

class Handler(BaseHTTPRequestHandler):
    server_version = "datalake-collector"

    def log_message(self, fmt, *args):   # sin una linea por peticion: el log queda para el recolector
        pass

    def _json(self, status: int, body):
        data = json.dumps(body, ensure_ascii=False, default=str).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        u = urlparse(self.path)
        try:
            if u.path == "/ingest":
                return self._ingest()
            if u.path == "/api/procesar":
                s = collect_now()
                up = upload_now()
                return self._json(200, {"recoleccion": {k: s[k] for k in ("archivos", "validas", "invalidas", "parquet_escritos")}, "subida": up})
            if u.path == "/api/compactar":
                return self._json(200, compact_now())
            return self._json(404, {"error": "no existe"})
        except Exception as e:  # noqa: BLE001
            return self._json(500, {"error": str(e)})

    def _ingest(self):
        if TOKEN and self.headers.get("X-Ingest-Token") != TOKEN:
            return self._json(401, {"error": "token de ingesta invalido"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 20 * 1024 * 1024:
            return self._json(400, {"error": "cuerpo vacio o demasiado grande"})
        data = self.rfile.read(n)
        name = f"{datetime.now(timezone.utc):%Y%m%dT%H%M%S}-{uuid.uuid4().hex[:8]}.jsonl"
        tmp = D["raw"] / (name + ".tmp")
        tmp.write_bytes(data if data.endswith(b"\n") else data + b"\n")
        tmp.rename(D["raw"] / name)   # el recolector solo ve archivos completos
        lines = data.count(b"\n") or 1
        STATE["lineas_recibidas"] += lines
        STATE["lotes_recibidos"] += 1
        return self._json(202, {"recibidas": lines})

    def do_GET(self):
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        try:
            if u.path in ("/health", "/"):
                return self._json(200, {"status": "UP"})
            if u.path == "/api/estado":
                with LOCK:
                    return self._json(200, {**STATE, "lago": report(ROOT), "configuracion": {
                        "nube": CLOUD, "intervalo_recoleccion_s": COLLECT_SECONDS, "intervalo_subida_s": UPLOAD_SECONDS,
                        "organizacion": "year=AAAA/month=MM/day=DD/service=<servicio>/part-*.parquet (UTC)",
                        "politica": "redaction_policy.json"}})
            if u.path == "/api/particiones":
                return self._json(200, partitions(q.get("prefijo", "")))
            if u.path.startswith("/api/consulta/"):
                name = u.path.rsplit("/", 1)[1]
                if name not in queries.QUERIES:
                    return self._json(404, {"error": f"consulta desconocida: {name}"})
                with LOCK:
                    con = queries.connect(ROOT, q.get("desde"), q.get("hasta"))
                    res = queries.run(con, queries.QUERIES[name][1])
                return self._json(200, {"consulta": name, "titulo": queries.QUERIES[name][0], **res})
            if u.path.startswith("/api/traza/"):
                with LOCK:
                    con = queries.connect(ROOT)
                    return self._json(200, queries.trace(con, u.path.rsplit("/", 1)[1]))
            return self._json(404, {"error": "no existe"})
        except SystemExit as e:
            return self._json(404, {"error": str(e)})
        except Exception as e:  # noqa: BLE001
            return self._json(500, {"error": f"{type(e).__name__}: {e}"})


def partitions(prefix: str) -> dict:
    """Un nivel del arbol del lago (espejo local del bucket)."""
    base = D["lake"]
    prefix = prefix.strip("/")
    if prefix and (".." in prefix or not all("=" in seg for seg in prefix.split("/"))):
        raise ValueError("prefijo invalido")
    cur = base / prefix if prefix else base
    out = {"prefijo": prefix, "carpetas": [], "archivos": []}
    if not cur.exists():
        return out
    for p in sorted(cur.iterdir()):
        if p.is_dir():
            files = list(p.rglob("*.parquet"))
            out["carpetas"].append({"nombre": p.name, "archivos": len(files), "bytes": sum(f.stat().st_size for f in files)})
        elif p.suffix == ".parquet":
            out["archivos"].append({"nombre": p.name, "bytes": p.stat().st_size,
                                    "modificado": datetime.fromtimestamp(p.stat().st_mtime, timezone.utc).isoformat()})
    return out


def main():
    log(f"iniciando en el puerto {PORT} (raiz {ROOT}, nube {CLOUD}, bucket {BUCKET or '-'})")
    hydrate()
    threading.Thread(target=loop, daemon=True, name="ciclo").start()
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()
