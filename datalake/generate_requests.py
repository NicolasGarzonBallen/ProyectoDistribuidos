"""Datos de ejemplo para la PRACTICA (pocos dias, 300 usuarios): escribe raw/*.jsonl con el mismo
formato del middleware, incluidos cuerpos con datos sensibles para comprobar que el recolector los limpia.

    python generate_requests.py --root datalake --start 2026-11-16 --days 3 --seed 7
"""
from __future__ import annotations

import argparse
from datetime import date, timedelta

from common import dirs
from sim_engine import Simulator


def main():
    ap = argparse.ArgumentParser(description="Genera peticiones de ejemplo (practica)")
    ap.add_argument("--root", default="datalake")
    ap.add_argument("--start", default="2026-11-16")
    ap.add_argument("--days", type=int, default=3)
    ap.add_argument("--users", type=int, default=300)
    ap.add_argument("--seed", type=int, default=7)
    a = ap.parse_args()
    sim = Simulator(dirs(a.root)["raw"], a.users, a.seed, courses=40, practice=True)
    start = date.fromisoformat(a.start)
    for i in range(a.days):
        s = sim.simulate_day(start + timedelta(days=i))
        print(f"  {s['fecha']}: {s['peticiones']:,} peticiones, {s['lineas']:,} lineas")
    print(f"RAW escrito en {a.root}/raw ({sim.lines_total:,} lineas)")


if __name__ == "__main__":
    main()
