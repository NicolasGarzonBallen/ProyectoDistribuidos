"""Consultas sobre el lago con DuckDB (todas las horas en UTC).

    python queries.py --root datalake                 # todas
    python queries.py --root datalake --only q1       # rutas mas usadas
    python queries.py --root datalake --only q3       # embudo login -> materias -> inscribir
    python queries.py --root datalake --trace <ID>    # recorrido de UNA peticion por todos los modulos
    python queries.py --root datalake --trace auto    # la traza reciente que paso por mas modulos
    python queries.py --root datalake --only q9       # privacidad: debe dar 0
    python queries.py --root datalake --only q7       # ultimo cupo: 201 y el resto 409 CupoAgotado
  Opcionales: --desde AAAA-MM-DD --hasta AAAA-MM-DD --json
"""
from __future__ import annotations

import argparse
import json
from datetime import date, datetime
from decimal import Decimal
from pathlib import Path

import duckdb

ENROLL_ROUTES = "('/api/inscripciones', '/api/mi/inscripciones')"

QUERIES = {
    "q1": ("Rutas mas usadas (Gateway)", """
        SELECT method AS metodo, route AS ruta, count(*) AS peticiones,
               round(100.0 * avg((status >= 400)::INT), 1) AS pct_error,
               quantile_cont(latency_ms, 0.5)::INT AS p50_ms, quantile_cont(latency_ms, 0.95)::INT AS p95_ms
        FROM t WHERE service = 'gateway' GROUP BY ALL ORDER BY peticiones DESC LIMIT 15"""),
    "q2": ("Errores por servicio y motivo", """
        SELECT service AS servicio, status AS codigo, coalesce(error_type, '-') AS motivo, count(*) AS peticiones
        FROM t WHERE status >= 400 GROUP BY ALL ORDER BY peticiones DESC LIMIT 20"""),
    "q3": ("Embudo: login -> ver materias -> inscribirse (usuarios distintos)", f"""
        WITH login AS (SELECT DISTINCT user_hash FROM t WHERE service = 'auth' AND route = '/api/auth/login'
                                                         AND status = 200 AND user_hash IS NOT NULL),
             mat   AS (SELECT DISTINCT user_hash FROM t WHERE service = 'gateway' AND method = 'GET'
                                                         AND route LIKE '/api/materias%' AND status < 400),
             ins   AS (SELECT DISTINCT user_hash FROM t WHERE service = 'gateway' AND method = 'POST'
                                                         AND route IN {ENROLL_ROUTES} AND status = 201)
        SELECT '1. Iniciaron sesion' AS paso, (SELECT count(*) FROM login) AS usuarios
        UNION ALL SELECT '2. Vieron materias', (SELECT count(*) FROM login JOIN mat USING (user_hash))
        UNION ALL SELECT '3. Se inscribieron', (SELECT count(*) FROM login JOIN mat USING (user_hash) JOIN ins USING (user_hash))
        ORDER BY paso"""),
    "q4": ("Latencia por servicio", """
        SELECT service AS servicio, count(*) AS peticiones,
               quantile_cont(latency_ms, 0.5)::INT AS p50_ms, quantile_cont(latency_ms, 0.95)::INT AS p95_ms,
               quantile_cont(latency_ms, 0.99)::INT AS p99_ms, round(100.0 * avg((status >= 500)::INT), 2) AS pct_5xx
        FROM t GROUP BY ALL ORDER BY peticiones DESC"""),
    "q5": ("Trafico por dia (Gateway)", """
        SELECT fecha, count(*) AS peticiones, count(DISTINCT user_hash) AS usuarios,
               round(100.0 * avg((status >= 400)::INT), 1) AS pct_error
        FROM t WHERE service = 'gateway' GROUP BY ALL ORDER BY fecha"""),
    "q6": ("Trazabilidad: peticiones que recorren varios modulos", """
        WITH tr AS (SELECT trace_id, count(DISTINCT service) AS servicios, count(*) AS lineas
                    FROM t WHERE trace_id IS NOT NULL GROUP BY 1)
        SELECT count(*) AS trazas, count(*) FILTER (WHERE servicios > 1) AS con_varios_modulos,
               round(avg(servicios), 2) AS servicios_promedio, max(servicios) AS max_servicios,
               round(avg(lineas), 2) AS lineas_promedio FROM tr"""),
    "q7": ("Ultimo cupo: intentos de inscripcion por curso con cupo agotado", """
        SELECT json_extract_string(request_body, '$.cursoId') AS curso, count(*) AS intentos,
               count(*) FILTER (WHERE status = 201) AS creadas,
               count(*) FILTER (WHERE error_type = 'CupoAgotado') AS cupo_agotado_409,
               count(*) FILTER (WHERE error_type = 'YaInscrito') AS ya_inscrito_409,
               strftime(min(ts), '%Y-%m-%d %H:%M:%S') AS primero, strftime(max(ts), '%Y-%m-%d %H:%M:%S') AS ultimo
        FROM t WHERE service = 'inscripciones' AND method = 'POST' AND route = '/api/inscriptions'
        GROUP BY 1 HAVING cupo_agotado_409 > 0 ORDER BY cupo_agotado_409 DESC LIMIT 15"""),
    "q8": ("Idempotencia: claves repetidas (reintentos que no duplicaron)", """
        SELECT idempotency_key AS clave, count(*) AS veces, list(status ORDER BY ts) AS codigos
        FROM t WHERE service = 'inscripciones' AND idempotency_key IS NOT NULL
        GROUP BY 1 HAVING count(*) > 1 ORDER BY veces DESC LIMIT 10"""),
    "q9": ("Privacidad: cuerpos con contrasena, correo, token o telefono (DEBE dar 0)", r"""
        SELECT count(*) AS filas_revisadas,
               count(*) FILTER (WHERE request_body IS NOT NULL AND (
                   request_body ILIKE '%password%' OR request_body ILIKE '%contrase%' OR request_body ILIKE '%token%'
                   OR request_body ILIKE '%authorization%' OR request_body ILIKE '%correo%' OR request_body ILIKE '%email%'
                   OR request_body ILIKE '%telefono%' OR request_body ILIKE '%phone%'
                   OR regexp_matches(request_body, '[^@\s"]+@[^@\s"]+\.[a-zA-Z]{2,}'))) AS cuerpos_sensibles,
               count(*) FILTER (WHERE user_hash IS NOT NULL AND NOT regexp_matches(user_hash, '^[0-9a-f]{16}$')) AS usuarios_sin_hash,
               count(*) FILTER (WHERE body_kind = 'binario' AND request_body IS NOT NULL) AS binarios_guardados
        FROM t"""),
}

TRACE_SQL = """
    SELECT strftime(ts - to_milliseconds(latency_ms), '%H:%M:%S.%g') AS inicio, strftime(ts, '%H:%M:%S.%g') AS fin,
           service AS servicio, instance AS instancia, method AS metodo, path AS ruta, status AS codigo,
           latency_ms, coalesce(error_type, '') AS motivo, role AS rol, coalesce(request_body, body_kind) AS cuerpo
    FROM t WHERE trace_id = ? ORDER BY ts - to_milliseconds(latency_ms), latency_ms DESC"""

AUTO_TRACE_SQL = """
    SELECT trace_id FROM t WHERE trace_id IS NOT NULL GROUP BY trace_id
    ORDER BY count(DISTINCT service) DESC, max(ts) DESC LIMIT 1"""


def connect(root, desde: str | None = None, hasta: str | None = None) -> duckdb.DuckDBPyConnection:
    files = list((Path(root) / "lake").glob("year=*/month=*/day=*/service=*/*.parquet"))
    if not files:
        raise SystemExit(f"No hay Parquet en {root}/lake (ejecute collector.py primero)")
    con = duckdb.connect()
    con.execute("SET TimeZone='UTC'")
    pattern = (Path(root).resolve() / "lake").as_posix() + "/year=*/month=*/day=*/service=*/*.parquet"
    where = []
    if desde:
        where.append(f"fecha >= DATE '{date.fromisoformat(desde)}'")
    if hasta:
        where.append(f"fecha <= DATE '{date.fromisoformat(hasta)}'")
    con.execute(f"""CREATE VIEW t AS SELECT * FROM (
        SELECT *, make_date(year::INT, month::INT, day::INT) AS fecha
        FROM read_parquet('{pattern}', hive_partitioning = true)) {'WHERE ' + ' AND '.join(where) if where else ''}""")
    return con


def run(con, sql: str, params=None) -> dict:
    cur = con.execute(sql, params or [])
    cols = [c[0] for c in cur.description]
    return {"columnas": cols, "filas": [[_plain(v) for v in r] for r in cur.fetchall()]}


def trace(con, trace_id: str) -> dict:
    if trace_id == "auto":
        row = con.execute(AUTO_TRACE_SQL).fetchone()
        if not row:
            return {"trace_id": None, "columnas": [], "filas": []}
        trace_id = row[0]
    out = run(con, TRACE_SQL, [trace_id])
    out["trace_id"] = trace_id
    return out


def _plain(v):
    if isinstance(v, (datetime, date)):
        return v.isoformat()
    if isinstance(v, Decimal):
        return float(v)
    return v


def print_table(title: str, res: dict):
    print(f"\n== {title}")
    cols, rows = res["columnas"], res["filas"]
    if not rows:
        print("   (sin filas)")
        return
    text = [[("" if v is None else str(v)) for v in r] for r in rows]
    widths = [min(60, max(len(c), *(len(r[i]) for r in text))) for i, c in enumerate(cols)]
    print("   " + "  ".join(c.ljust(w) for c, w in zip(cols, widths)))
    print("   " + "  ".join("-" * w for w in widths))
    for r in text:
        print("   " + "  ".join(v[:w].ljust(w) for v, w in zip(r, widths)))


def main():
    ap = argparse.ArgumentParser(description="Consultas del data lake (DuckDB)")
    ap.add_argument("--root", default="datalake")
    ap.add_argument("--only", choices=sorted(QUERIES))
    ap.add_argument("--trace")
    ap.add_argument("--desde")
    ap.add_argument("--hasta")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args()
    con = connect(a.root, a.desde, a.hasta)
    if a.trace:
        res = trace(con, a.trace)
        if a.json:
            print(json.dumps(res, ensure_ascii=False, indent=2))
        else:
            print_table(f"Recorrido de la peticion trace_id={res['trace_id']}", res)
        return
    names = [a.only] if a.only else sorted(QUERIES)
    results = {n: run(con, QUERIES[n][1]) for n in names}
    if a.json:
        print(json.dumps(results, ensure_ascii=False, indent=2))
        return
    for n in names:
        print_table(f"{n} · {QUERIES[n][0]}", results[n])


if __name__ == "__main__":
    main()
