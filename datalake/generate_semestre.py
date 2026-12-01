"""Simula un semestre completo (DATOS SIMULADOS, ids sinteticos) y lo deja en raw/ para collector.py.

    python generate_semestre.py --root datalake_sim --start 2026-02-01 --days 181 --students 3000 --seed 42

Genera y escribe DIA POR DIA (un archivo raw/sim-AAAAMMDD.jsonl por dia), sin acumular el semestre en
memoria. Con --collect-every N ejecuta el recolector cada N dias para que raw/ no crezca demasiado.
Es reproducible: misma semilla y mismos parametros = mismos datos. Los supuestos estan en
sim_engine.SUPUESTOS y en la tabla del README; tambien se escriben en <root>/supuestos.json.
"""
from __future__ import annotations

import argparse
import json
import time
from datetime import date, timedelta

from collector import Collector
from common import dirs
from sim_engine import EPOCAS, MEZCLAS, SUPUESTOS, Simulator


def main():
    ap = argparse.ArgumentParser(description="Simulador del semestre")
    ap.add_argument("--root", default="datalake_sim")
    ap.add_argument("--start", default="2026-02-01")
    ap.add_argument("--days", type=int, default=181)
    ap.add_argument("--students", type=int, default=3000)
    ap.add_argument("--courses", type=int, default=360)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--collect-every", type=int, default=0, help="0 = no ejecutar el recolector (hagalo aparte)")
    a = ap.parse_args()
    d = dirs(a.root)
    sim = Simulator(d["raw"], a.students, a.seed, courses=a.courses)
    start = date.fromisoformat(a.start)
    t0 = time.time()
    dias = []
    for i in range(a.days):
        s = sim.simulate_day(start + timedelta(days=i))
        dias.append(s)
        if i % 10 == 0 or s["epoca"] == "inscripcion":
            print(f"  {s['fecha']} {s['epoca']:<15} {s['peticiones']:>8,} peticiones {s['lineas']:>9,} lineas  pico {s['pico_por_minuto']:>5}/min")
        if a.collect_every and (i + 1) % a.collect_every == 0:
            Collector(a.root).run()
    (d["root"] / "supuestos.json").write_text(json.dumps({
        "nota": "DATOS SIMULADOS: usuarios y peticiones sinteticos, no corresponden a personas reales",
        "parametros": vars(a), "supuestos": SUPUESTOS, "epocas": EPOCAS, "mezclas": MEZCLAS,
        "totales": {"peticiones": sum(x.get("peticiones", 0) for x in dias), "lineas": sim.lines_total,
                    "inscripciones_creadas": sim.next_insc - 1, "cupos_totales": sum(sim.capacity)},
        "por_dia": dias,
    }, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"Listo en {time.time() - t0:.0f} s: {sim.lines_total:,} lineas RAW · {sim.next_insc - 1:,} inscripciones · "
          f"{sum(sim.capacity):,} cupos. Siguiente: python collector.py --root {a.root}")


if __name__ == "__main__":
    main()
