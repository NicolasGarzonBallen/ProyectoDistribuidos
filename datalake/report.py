"""Reporte del lago: archivos, filas y tamano (para comparar antes y despues de compactar).

    python report.py --root datalake [--json]
"""
from __future__ import annotations

import argparse
import json
from collections import defaultdict

import pyarrow.parquet as pq

from common import dirs, human


def report(root) -> dict:
    d = dirs(root)
    files = list(d["lake"].glob("year=*/month=*/day=*/service=*/*.parquet"))
    by_service = defaultdict(lambda: {"archivos": 0, "filas": 0, "bytes": 0})
    days = set()
    rows = size = 0
    for f in files:
        n = pq.ParquetFile(f).metadata.num_rows
        b = f.stat().st_size
        svc = f.parent.name.split("=", 1)[1]
        by_service[svc]["archivos"] += 1
        by_service[svc]["filas"] += n
        by_service[svc]["bytes"] += b
        days.add("/".join(p.split("=")[1] for p in f.parts[-5:-2]))
        rows += n
        size += b
    raw = list(d["raw"].glob("*.jsonl"))
    return {
        "archivos": len(files), "filas": rows, "bytes": size,
        "tamano_medio_bytes": round(size / len(files)) if files else 0,
        "filas_por_archivo": round(rows / len(files)) if files else 0,
        "dias": len(days), "primer_dia": min(days) if days else None, "ultimo_dia": max(days) if days else None,
        "por_servicio": dict(sorted(by_service.items())),
        "raw_pendientes": len(raw), "raw_bytes": sum(f.stat().st_size for f in raw),
    }


def main():
    ap = argparse.ArgumentParser(description="Archivos, filas y tamano del lago")
    ap.add_argument("--root", default="datalake")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args()
    r = report(a.root)
    if a.json:
        print(json.dumps(r, indent=2))
        return
    print(f"Lago {a.root}/lake: {r['archivos']} archivos Parquet · {r['filas']:,} filas · {human(r['bytes'])}")
    print(f"  tamano medio por archivo: {human(r['tamano_medio_bytes'])} · {r['filas_por_archivo']:,} filas por archivo")
    print(f"  dias: {r['dias']} ({r['primer_dia']} a {r['ultimo_dia']}) · RAW pendiente: {r['raw_pendientes']} archivos")
    print(f"  {'servicio':<14}{'archivos':>10}{'filas':>14}{'tamano':>12}")
    for s, v in r["por_servicio"].items():
        print(f"  {s:<14}{v['archivos']:>10}{v['filas']:>14,}{human(v['bytes']):>12}")


if __name__ == "__main__":
    main()
