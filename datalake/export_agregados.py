"""Agregados del semestre simulado para el artefacto de analitica (Paso 8 de la guia).

    python export_agregados.py --root ../datalake_sim --out ../analitica

Todas las cifras salen de consultas DuckDB sobre el lago Parquet (nada escrito a mano). Escribe:
  - <out>/agregados/*.csv          una tabla por vista (evidencia y para abrir en Excel)
  - <out>/agregados/datos.json     todo junto, con fuente, rango de fechas y fecha de generacion
  - <out>/analitica_semestre.html  el artefacto con los datos incluidos (funciona sin el lago en vivo)
"""
from __future__ import annotations

import argparse
import csv
import json
from datetime import datetime, timezone
from pathlib import Path

from queries import connect
from report import report

LOCAL = "ts - INTERVAL 5 HOUR"            # hora de Colombia (UTC-5) solo para el patron horario
GW = "service = 'gateway'"
ENROLL = "route IN ('/api/inscripciones', '/api/mi/inscripciones') AND method = 'POST'"

SQL = {
    "trafico_diario": f"""
        SELECT fecha, count(*) AS peticiones, count(DISTINCT user_hash) AS usuarios,
               count(*) FILTER (WHERE {ENROLL}) AS inscripciones_intentadas,
               count(*) FILTER (WHERE {ENROLL} AND status = 201) AS inscripciones_creadas,
               round(100.0 * avg((status >= 500)::INT), 3) AS pct_5xx
        FROM t WHERE {GW} GROUP BY fecha ORDER BY fecha""",
    "minutos_pico": f"""
        SELECT strftime(date_trunc('minute', ts), '%Y-%m-%d %H:%M') AS minuto_utc, count(*) AS peticiones,
               count(*) FILTER (WHERE {ENROLL}) AS inscripciones
        FROM t WHERE {GW} GROUP BY 1 ORDER BY peticiones DESC LIMIT 15""",
    "apertura_por_minuto": f"""
        SELECT strftime(date_trunc('minute', ts), '%H:%M') AS minuto_utc, count(*) AS peticiones,
               count(*) FILTER (WHERE {ENROLL}) AS inscripciones,
               count(*) FILTER (WHERE error_type = 'CupoAgotado') AS cupo_agotado,
               count(*) FILTER (WHERE status >= 500) AS errores_5xx,
               quantile_cont(latency_ms, 0.95)::INT AS p95_ms
        FROM t WHERE {GW} AND fecha = DATE '2026-02-02' AND hour(ts) BETWEEN 12 AND 16 GROUP BY 1 ORDER BY 1""",
    "mezcla": f"""
        SELECT method AS metodo, route AS ruta, count(*) AS peticiones,
               round(100.0 * count(*) / sum(count(*)) OVER (), 2) AS pct
        FROM t WHERE {GW} GROUP BY ALL ORDER BY peticiones DESC LIMIT 20""",
    "mezcla_por_epoca": f"""
        SELECT fecha, route AS ruta, count(*) AS peticiones FROM t WHERE {GW} GROUP BY ALL""",
    "calidad": f"""
        WITH m AS (SELECT date_trunc('minute', ts) AS minuto, count(*) AS rpm FROM t WHERE {GW} GROUP BY 1),
             umbral AS (SELECT quantile_cont(rpm, 0.99) AS u FROM m),
             g AS (SELECT t.*, m.rpm >= (SELECT u FROM umbral) AS pico
                   FROM t JOIN m ON date_trunc('minute', t.ts) = m.minuto WHERE {GW})
        SELECT CASE WHEN pico THEN 'Minutos pico (top 1%)' ELSE 'Resto del semestre' END AS periodo,
               (SELECT round(u) FROM umbral) AS umbral_rpm, count(*) AS peticiones,
               quantile_cont(latency_ms, 0.5)::INT AS p50_ms, quantile_cont(latency_ms, 0.95)::INT AS p95_ms,
               quantile_cont(latency_ms, 0.99)::INT AS p99_ms,
               round(100.0 * avg((status = 409)::INT), 2) AS pct_409,
               round(100.0 * avg((status >= 500)::INT), 3) AS pct_5xx,
               round(100.0 * avg(coalesce(error_type = 'CupoAgotado', false)::INT), 2) AS pct_cupo_agotado
        FROM g GROUP BY pico ORDER BY pico DESC""",
    "calidad_inscripcion": f"""
        WITH m AS (SELECT date_trunc('minute', ts) AS minuto, count(*) AS rpm FROM t WHERE {GW} GROUP BY 1),
             umbral AS (SELECT quantile_cont(rpm, 0.99) AS u FROM m)
        SELECT CASE WHEN m.rpm >= (SELECT u FROM umbral) THEN 'Minutos pico (top 1%)' ELSE 'Resto del semestre' END AS periodo,
               count(*) AS inscripciones, quantile_cont(latency_ms, 0.5)::INT AS p50_ms,
               quantile_cont(latency_ms, 0.95)::INT AS p95_ms,
               round(100.0 * avg((status = 409)::INT), 2) AS pct_409,
               round(100.0 * avg((status >= 500)::INT), 2) AS pct_5xx
        FROM t JOIN m ON date_trunc('minute', t.ts) = m.minuto
        WHERE {GW} AND {ENROLL} GROUP BY 1 ORDER BY 1""",
    "servicios_pico": """
        SELECT service AS servicio, max(rpm) AS max_por_minuto, round(avg(rpm), 1) AS promedio_por_minuto_activo,
               quantile_cont(rpm, 0.99)::INT AS p99_por_minuto
        FROM (SELECT service, date_trunc('minute', ts) AS m, count(*) AS rpm FROM t GROUP BY 1, 2) GROUP BY 1 ORDER BY 2 DESC""",
    "embudo": f"""
        WITH login AS (SELECT DISTINCT user_hash FROM t WHERE service = 'auth' AND route = '/api/auth/login' AND status = 200 AND role = 'ESTUDIANTE'),
             mat AS (SELECT DISTINCT user_hash FROM t WHERE {GW} AND method = 'GET' AND route LIKE '/api/materias%' AND status < 400),
             ins AS (SELECT DISTINCT user_hash FROM t WHERE {GW} AND {ENROLL} AND status = 201)
        SELECT '1. Iniciaron sesion' AS paso, (SELECT count(*) FROM login) AS usuarios
        UNION ALL SELECT '2. Vieron materias o cursos', (SELECT count(*) FROM login JOIN mat USING (user_hash))
        UNION ALL SELECT '3. Se inscribieron', (SELECT count(*) FROM login JOIN mat USING (user_hash) JOIN ins USING (user_hash))
        ORDER BY paso""",
    "mapa_calor": f"""
        SELECT isodow({LOCAL}) AS dia_semana, hour({LOCAL}) AS hora_colombia, count(*) AS peticiones
        FROM t WHERE {GW} GROUP BY ALL ORDER BY 1, 2""",
    "errores": f"""
        SELECT coalesce(error_type, '-') AS motivo, status AS codigo, count(*) AS peticiones
        FROM t WHERE {GW} AND status >= 400 GROUP BY ALL ORDER BY peticiones DESC""",
    "cache_catalogo": f"""
        WITH tr AS (SELECT trace_id, count(*) AS lineas FROM t WHERE trace_id IS NOT NULL GROUP BY 1)
        SELECT count(*) AS lecturas_catalogo, count(*) FILTER (WHERE tr.lineas = 1) AS servidas_por_cache,
               round(100.0 * count(*) FILTER (WHERE tr.lineas = 1) / count(*), 1) AS hit_ratio,
               max(rpm) AS max_lecturas_por_minuto
        FROM t JOIN tr USING (trace_id)
        JOIN (SELECT date_trunc('minute', ts) AS m, count(*) AS rpm FROM t WHERE service = 'gateway' AND route = '/api/materias' GROUP BY 1) x
          ON date_trunc('minute', t.ts) = x.m
        WHERE t.service = 'gateway' AND t.route = '/api/materias' AND t.method = 'GET'""",
    "rango": "SELECT strftime(min(ts), '%Y-%m-%dT%H:%M') AS desde, strftime(max(ts), '%Y-%m-%dT%H:%M') AS hasta, count(*) AS filas, count(DISTINCT user_hash) AS usuarios FROM t",
}


def main():
    ap = argparse.ArgumentParser(description="Agregados del semestre simulado para el artefacto")
    ap.add_argument("--root", default="../datalake_sim")
    ap.add_argument("--out", default="../analitica")
    a = ap.parse_args()
    out = Path(a.out)
    (out / "agregados").mkdir(parents=True, exist_ok=True)
    con = connect(a.root)
    data = {}
    for name, sql in SQL.items():
        cur = con.execute(sql)
        cols = [c[0] for c in cur.description]
        rows = [[(v.isoformat() if hasattr(v, "isoformat") else (float(v) if v.__class__.__name__ == "Decimal" else v)) for v in r] for r in cur.fetchall()]
        if name == "mezcla_por_epoca":
            data[name] = {"columnas": cols, "filas": rows}
            continue
        data[name] = {"columnas": cols, "filas": rows}
        with (out / "agregados" / f"{name}.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(cols)
            w.writerows(rows)
        print(f"  {name}: {len(rows)} filas")
    sup_path = Path(a.root) / "supuestos.json"
    sup = json.loads(sup_path.read_text(encoding="utf-8")) if sup_path.exists() else {}
    meta = {
        "generado": datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
        "fuente": f"Consultas DuckDB sobre {Path(a.root).name}/lake (Parquet, particiones year=/month=/day=/service=); servicio gateway salvo indicacion",
        "lago": report(a.root),
        "supuestos": sup.get("supuestos"), "epocas": sup.get("epocas"), "mezclas": sup.get("mezclas"),
        "parametros": sup.get("parametros"), "totales_simulador": sup.get("totales"),
    }
    data["meta"] = meta
    # la mezcla por epoca se agrega aqui por epoca del calendario (menos filas en el artefacto)
    epocas = sup.get("epocas") or []

    def epoca(fecha: str) -> str:
        md = fecha[5:10]
        for ini, fin, nombre, *_ in epocas:
            if ini <= md <= fin:
                return nombre
        return "clases"
    agg = {}
    for fecha, ruta, n in data.pop("mezcla_por_epoca")["filas"]:
        e = epoca(str(fecha))
        agg.setdefault(e, {}).setdefault(ruta, 0)
        agg[e][ruta] += n
    data["mezcla_por_epoca"] = agg
    (out / "agregados" / "datos.json").write_text(json.dumps(data, ensure_ascii=False, default=str), encoding="utf-8")
    template = Path(__file__).resolve().parent.parent / "analitica" / "plantilla.html"
    if template.exists():
        html = template.read_text(encoding="utf-8").replace("/*__DATOS__*/null", json.dumps(data, ensure_ascii=False, default=str))
        (out / "analitica_semestre.html").write_text(html, encoding="utf-8")
        print(f"Artefacto: {out / 'analitica_semestre.html'}")
    print(f"Agregados en {out / 'agregados'}")


if __name__ == "__main__":
    main()
