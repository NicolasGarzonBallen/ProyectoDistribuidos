"""Baja del bucket una copia del lago para analizarla (rol de LECTURA: credencial con permiso Reader).

    python download.py --root datalake_copia --cloud ibm --bucket logs-datalake-grupo4 [--prefix simulado] [--days 30]

Tambien lo usa el recolector al arrancar: como el disco de Code Engine es efimero, recupera las
particiones recientes del bucket para que compactar y --prune no pierdan nada.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone

from common import dirs, list_keys, s3_client


def download(root, cloud: str, bucket: str, prefix: str = "", days: int | None = None, endpoint: str | None = None,
             client=None, verbose: bool = True) -> dict:
    lake = dirs(root)["lake"]
    client = client or s3_client(cloud, endpoint)
    pre = (prefix.strip("/") + "/") if prefix else ""
    since = (datetime.now(timezone.utc) - timedelta(days=days)).date() if days else None
    stats = {"bajados": 0, "ya_estaban": 0}
    for key, size in list_keys(client, bucket, pre + "year=").items():
        rel = key[len(pre):]
        if not rel.endswith(".parquet"):
            continue
        if since:
            v = dict(seg.split("=") for seg in rel.split("/")[:3])
            if datetime(int(v["year"]), int(v["month"]), int(v["day"])).date() < since:
                continue
        target = lake / rel
        if target.exists() and target.stat().st_size == size:
            stats["ya_estaban"] += 1
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        client.download_file(bucket, key, str(target))
        stats["bajados"] += 1
    if verbose:
        print(f"Bajados {stats['bajados']} archivos ({stats['ya_estaban']} ya estaban) a {lake}")
    return stats


def main():
    ap = argparse.ArgumentParser(description="Copia local del lago desde el bucket")
    ap.add_argument("--root", default="datalake_copia")
    ap.add_argument("--cloud", required=True, choices=["ibm", "aws", "s3"])
    ap.add_argument("--bucket", required=True)
    ap.add_argument("--prefix", default="")
    ap.add_argument("--days", type=int, default=None)
    ap.add_argument("--endpoint", default=None)
    a = ap.parse_args()
    download(a.root, a.cloud, a.bucket, a.prefix, a.days, a.endpoint)


if __name__ == "__main__":
    main()
