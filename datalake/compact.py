"""Compactacion: une los Parquet pequenos de cada particion de dias ya cerrados en uno solo.

    python compact.py --root datalake [--today 2026-11-25]

Problema de archivos pequenos: el recolector escribe un archivo por corrida (cada minuto en la nube),
asi que un dia puede terminar con cientos de archivos de pocos KB. Cada archivo es una lectura aparte
(y en un bucket, una peticion HTTP aparte), con su propio encabezado y estadisticas. Una vez el dia
cerro, se reescribe la particion como un unico part-compact-<hash>.parquet ordenado por ts.
Solo toca dias ANTERIORES a --today (por defecto hoy en UTC), porque el dia en curso sigue creciendo.
"""
from __future__ import annotations

import argparse
import hashlib
from datetime import date, datetime, timezone
from pathlib import Path

import pyarrow as pa
import pyarrow.parquet as pq

from common import SCHEMA, dirs


def partition_date(part: Path) -> date:
    v = {k: int(x) for k, x in (seg.split("=") for seg in part.parts[-4:-1])}
    return date(v["year"], v["month"], v["day"])


def compact(root, today: date | None = None, verbose: bool = True) -> dict:
    lake = dirs(root)["lake"]
    today = today or datetime.now(timezone.utc).date()
    stats = {"particiones": 0, "archivos_antes": 0, "archivos_despues": 0, "tocadas": []}
    for part in sorted(lake.glob("year=*/month=*/day=*/service=*")):
        files = sorted(part.glob("*.parquet"))
        if len(files) < 2 or partition_date(part) >= today:
            continue
        table = pa.concat_tables([pq.read_table(f, schema=SCHEMA) for f in files]).sort_by("ts")
        digest = hashlib.sha1("".join(f.name for f in files).encode()).hexdigest()[:6]
        target = part / f"part-compact-{digest}.parquet"
        tmp = part / (target.name + ".tmp")
        pq.write_table(table, tmp, compression="zstd", row_group_size=250_000)
        for f in files:
            f.unlink()
        tmp.rename(target)
        stats["particiones"] += 1
        stats["archivos_antes"] += len(files)
        stats["archivos_despues"] += 1
        stats["tocadas"].append(str(part.relative_to(lake)).replace("\\", "/"))
        if verbose:
            print(f"  {part.relative_to(lake)}: {len(files)} archivos -> 1 ({table.num_rows} filas)")
    return stats


def main():
    ap = argparse.ArgumentParser(description="Une los Parquet pequenos de los dias cerrados")
    ap.add_argument("--root", default="datalake")
    ap.add_argument("--today", default=None, help="AAAA-MM-DD: se compactan los dias anteriores (por defecto hoy UTC)")
    a = ap.parse_args()
    s = compact(a.root, date.fromisoformat(a.today) if a.today else None)
    print(f"Compactadas {s['particiones']} particiones: {s['archivos_antes']} archivos -> {s['archivos_despues']}")


if __name__ == "__main__":
    main()
