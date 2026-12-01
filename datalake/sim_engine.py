"""Motor de simulacion: produce las MISMAS lineas JSON que el middleware real (mismos campos, mismas
rutas, mismo recorrido por los modulos con el mismo trace_id) para usuarios sinteticos.

Se usa desde generate_requests.py (practica, pocos dias) y generate_semestre.py (semestre completo).
Las lineas se escriben en raw/ y entran al lago por collector.py, igual que las reales.

Supuestos principales (ver SUPUESTOS y la tabla del README):
  - Calendario: inscripcion con apertura masiva, adiciones y cancelaciones, parciales, semana santa,
    finales, cierre y vacaciones; cada epoca cambia cuantas sesiones hay y que se pide.
  - Horario en hora de Colombia (UTC-5) con picos en la manana, despues de almuerzo y en la noche;
    fines de semana con menos trafico. Todo se guarda en UTC.
  - Apertura de inscripciones: buena parte de los estudiantes entra en los primeros minutos; los cupos
    de los cursos populares se agotan (409 CupoAgotado) y la carga sube la latencia y produce 503.
"""
from __future__ import annotations

import json
import math
import random
from bisect import bisect
from collections import Counter
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

COL = timezone(timedelta(hours=-5))

# ------------------------------------------------------------------ supuestos (documentados en el README)
SUPUESTOS = {
    "poblacion": "3000 estudiantes, 120 docentes y 3 administradores con ids sinteticos (est00001, doc001, adm1)",
    "sesiones": "sesiones por estudiante y dia habil segun la epoca (0.06 en vacaciones a 1.6 en inscripcion); fin de semana x0.45 (sab) y x0.3 (dom)",
    "horario": "hora de Colombia: picos 7-11 h, 14-17 h y 19-22 h; madrugada casi nula",
    "apertura": "inscripcion abre el lunes 2 de febrero a las 08:00: el 60% de las sesiones de ese dia empieza en los primeros minutos (exponencial, media 7 min); el ultimo dia (6 de febrero) el 45% de las sesiones llega entre las 21:00 y las 24:00",
    "cupos": "360 cursos de 25 a 45 cupos con popularidad Zipf: los cursos populares se agotan en la apertura",
    "intentos": "cada estudiante busca 4 a 6 cursos; si un curso no tiene cupo (409) intenta otro; 4% de doble clic (misma Idempotency-Key); 2% intenta un curso donde ya esta",
    "carga": "latencia = base x (1 + (peticiones por minuto / capacidad)^2); por encima de la capacidad de Inscripciones aparece 503",
    "cache": "80% de las lecturas del catalogo de materias son HIT (no llegan al modulo)",
}

EPOCAS = [  # (desde, hasta inclusive, nombre, sesiones por estudiante en dia habil, mezcla)
    ("02-01", "02-01", "preinscripcion", 0.25, "catalogo"),
    ("02-02", "02-06", "inscripcion", 1.6, "inscripcion"),
    ("02-07", "02-08", "inicio", 0.5, "clases"),
    ("02-09", "02-20", "adiciones", 0.8, "adiciones"),
    ("02-21", "03-15", "clases", 0.45, "clases"),
    ("03-16", "03-27", "parciales1", 0.9, "parciales"),
    ("03-28", "04-05", "semana_santa", 0.12, "clases"),
    ("04-06", "05-03", "clases", 0.45, "clases"),
    ("05-04", "05-15", "parciales2", 0.9, "parciales"),
    ("05-16", "05-31", "clases", 0.45, "clases"),
    ("06-01", "06-12", "finales", 1.0, "parciales"),
    ("06-13", "06-19", "cierre", 0.7, "cierre"),
    ("06-20", "07-26", "vacaciones", 0.06, "catalogo"),
    ("07-27", "07-31", "preinscripcion", 0.3, "catalogo"),
]

# Mezcla de acciones del estudiante por tipo de epoca (proporciones declaradas)
MEZCLAS = {
    "inscripcion": {"ver_materias": 22, "ver_cursos": 20, "inscribir": 34, "mis_inscripciones": 12, "detalle": 6, "perfil": 6},
    "adiciones": {"ver_materias": 15, "ver_cursos": 18, "inscribir": 14, "cancelar": 10, "mis_inscripciones": 18, "detalle": 10, "perfil": 5, "subir_foto": 5, "contacto": 5},
    "clases": {"ver_materias": 22, "descargar_pdf": 22, "mis_inscripciones": 18, "detalle": 16, "perfil": 10, "subir_foto": 4, "contacto": 4, "ver_cursos": 4},
    "parciales": {"descargar_pdf": 34, "mis_inscripciones": 24, "detalle": 18, "ver_materias": 14, "perfil": 6, "ver_cursos": 4},
    "cierre": {"mis_inscripciones": 40, "detalle": 30, "descargar_pdf": 10, "ver_materias": 10, "perfil": 10},
    "catalogo": {"ver_materias": 40, "ver_cursos": 30, "perfil": 15, "detalle": 15},
}

# Perfil horario (hora de Colombia, 0-23): peso relativo de inicio de sesion
HORARIO = [0.2, 0.1, 0.05, 0.05, 0.1, 0.4, 1.5, 4.0, 6.5, 7.0, 6.5, 5.0, 3.5, 3.0, 5.5, 6.0, 5.5, 4.5, 4.0, 5.5, 6.0, 5.0, 3.0, 1.2]
FIN_DE_SEMANA = {5: 0.45, 6: 0.3}   # sabado, domingo

# Latencia base de cada modulo (mediana en ms) y capacidad (peticiones por minuto antes de degradarse)
BASE_MS = {"gateway": 6, "auth": 70, "estudiantes": 28, "materias": 24, "inscripciones": 38}
CAPACIDAD = {"gateway": 1400, "auth": 500, "estudiantes": 900, "materias": 1000, "inscripciones": 380}
INSTANCIAS = {"gateway": ["api-gateway-00031-6f9d8"], "auth": ["auth-service-00012-2b7c4"],
              "estudiantes": ["student-service-00019-8a1e2"], "materias": ["subject-service-00022-c41d7"],
              "inscripciones": ["inscription-service-00027-9e3b1"]}
PERIODO = "2026-1"


@dataclass
class Call:
    service: str
    method: str
    path: str
    status: int = 200
    query: str | None = None
    body: object = None
    error_type: str | None = None


@dataclass
class Action:
    ts: datetime
    user: str
    role: str
    kind: str
    sid: int | None = None
    extra: dict = field(default_factory=dict)


class Simulator:
    def __init__(self, raw_dir: Path, students: int, seed: int, courses: int = 360, practice: bool = False):
        self.rng = random.Random(seed)
        self.raw = Path(raw_dir)
        self.raw.mkdir(parents=True, exist_ok=True)
        self.students = students
        self.practice = practice
        r = self.rng
        # Estudiantes: actividad lognormal (algunos entran mucho, otros casi nunca)
        self.activity = [r.lognormvariate(0, 0.6) for _ in range(students)]
        self.act_cum = list(_cumsum(self.activity))
        self.target = [r.randint(4, 6) for _ in range(students)]
        self.enrolled: list[dict[int, int]] = [dict() for _ in range(students)]   # curso -> id inscripcion
        # Cursos con popularidad Zipf y cupo limitado
        self.n_courses = courses
        self.capacity = [r.randint(25, 45) for _ in range(courses)]
        self.taken = [0] * courses
        self.pop_cum = list(_cumsum([1 / (i + 1) ** 0.9 for i in range(courses)]))
        self.course_docent = [r.randint(1, 120) for _ in range(courses)]
        self.subjects = [r.randint(1, 50) for _ in range(courses)]
        self.next_insc = 1
        self.lines_total = 0
        self._day_lines = 0

    # ------------------------------------------------------------------ calendario
    def epoch(self, d: date):
        md = d.strftime("%m-%d")
        for a, b, name, rate, mix in EPOCAS:
            if a <= md <= b:
                return name, rate, mix
        return "clases", 0.45, "clases"

    def plan_day(self, d: date) -> list[Action]:
        r = self.rng
        name, rate, mix = (("practica", 0.8, "adiciones") if self.practice else self.epoch(d))
        rate *= FIN_DE_SEMANA.get(d.weekday(), 1.0)
        actions: list[Action] = []
        n_sessions = _poisson(r, self.students * rate)
        opening = name == "inscripcion" and d.weekday() == 0 and d.day <= 7
        last_day = name == "inscripcion" and d.strftime("%m-%d") == "02-06"
        for _ in range(n_sessions):
            sid = bisect(self.act_cum, r.random() * self.act_cum[-1])
            sid = min(sid, self.students - 1)
            if opening and r.random() < 0.6:
                start = datetime(d.year, d.month, d.day, 8, 0, tzinfo=COL) + timedelta(seconds=r.expovariate(1 / 420))
            elif last_day and r.random() < 0.45:
                start = datetime(d.year, d.month, d.day, 21, 0, tzinfo=COL) + timedelta(seconds=r.uniform(0, 3 * 3600 - 60))
            else:
                start = self._random_time(d)
            actions.extend(self._session(sid, start, mix))
        # Docentes: revisan cursos y registran notas (mas en parciales y cierre)
        doc_rate = {"parciales1": 1.2, "parciales2": 1.2, "finales": 1.5, "cierre": 2.0}.get(name, 0.3)
        doc_rate *= FIN_DE_SEMANA.get(d.weekday(), 1.0)
        for _ in range(_poisson(r, 120 * doc_rate)):
            actions.extend(self._docent_session(r.randint(1, 120), self._random_time(d), name))
        # Administradores: gestion diaria (mas en inscripcion)
        for _ in range(_poisson(r, (25 if name in ("inscripcion", "adiciones") else 6) * FIN_DE_SEMANA.get(d.weekday(), 1.0))):
            actions.extend(self._admin_session(r.randint(1, 3), self._random_time(d)))
        # Ruido de seguridad: tokens vencidos y accesos no permitidos
        for _ in range(_poisson(r, len(actions) * 0.006)):
            a = r.choice(actions)
            actions.append(Action(a.ts + timedelta(seconds=r.uniform(1, 30)), a.user, a.role,
                                  r.choice(["token_vencido", "prohibido"]), a.sid))
        actions.sort(key=lambda a: a.ts)
        return actions

    def _random_time(self, d: date) -> datetime:
        r = self.rng
        h = r.choices(range(24), HORARIO)[0]
        return datetime(d.year, d.month, d.day, h, tzinfo=COL) + timedelta(seconds=r.uniform(0, 3599))

    def _session(self, sid: int, start: datetime, mix: str) -> list[Action]:
        r = self.rng
        user = f"est{sid + 1:05d}"
        acts = [Action(start, user, "ESTUDIANTE", "login", sid)]
        t = start
        kinds, weights = zip(*MEZCLAS[mix].items())
        n = max(1, int(r.lognormvariate(1.4, 0.5)))
        if mix == "inscripcion":
            n = max(n, self.target[sid] + 3)
        for _ in range(n):
            t += timedelta(seconds=r.expovariate(1 / 25))
            acts.append(Action(t, user, "ESTUDIANTE", r.choices(kinds, weights)[0], sid))
        return acts

    def _docent_session(self, did: int, start: datetime, epoch: str) -> list[Action]:
        r = self.rng
        user = f"doc{did:03d}"
        acts = [Action(start, user, "DOCENTE", "login"), Action(start + timedelta(seconds=4), user, "DOCENTE", "doc_cursos")]
        t = start + timedelta(seconds=10)
        grading = epoch in ("parciales1", "parciales2", "finales", "cierre")
        for _ in range(r.randint(1, 3)):
            t += timedelta(seconds=r.uniform(5, 40))
            acts.append(Action(t, user, "DOCENTE", "doc_inscritos", extra={"did": did}))
            if grading:
                for _ in range(r.randint(5, 25)):
                    t += timedelta(seconds=r.uniform(4, 20))
                    acts.append(Action(t, user, "DOCENTE", "doc_nota", extra={"did": did}))
        return acts

    def _admin_session(self, aid: int, start: datetime) -> list[Action]:
        r = self.rng
        user = f"adm{aid}"
        acts = [Action(start, user, "ADMIN", "login")]
        t = start
        for _ in range(r.randint(3, 10)):
            t += timedelta(seconds=r.uniform(5, 60))
            acts.append(Action(t, user, "ADMIN", r.choices(["adm_estudiantes", "adm_cursos", "adm_editar_materia", "adm_inscripciones", "adm_crear_estudiante"], [30, 25, 8, 30, 7])[0]))
        return acts

    # ------------------------------------------------------------------ ejecucion de un dia
    def simulate_day(self, d: date) -> dict:
        actions = self.plan_day(d)
        # carga por minuto y servicio (para latencia y 503): primero se estima con el gateway
        per_min = Counter(a.ts.astimezone(timezone.utc).strftime("%H%M") for a in actions)
        out = (self.raw / f"sim-{d:%Y%m%d}.jsonl").open("w", encoding="utf-8")
        counts = Counter()
        for a in actions:
            minute = a.ts.astimezone(timezone.utc).strftime("%H%M")
            calls, gw = self._resolve(a, per_min[minute])
            self._emit(out, a, calls, gw, per_min[minute])
            counts["peticiones"] += 1
        out.close()
        counts["lineas"] = self._day_lines
        self._day_lines = 0
        return {"fecha": d.isoformat(), "epoca": self.epoch(d)[0] if not self.practice else "practica", **counts,
                "pico_por_minuto": max(per_min.values()) if per_min else 0}

    def _pick_course(self) -> int:
        return min(bisect(self.pop_cum, self.rng.random() * self.pop_cum[-1]), self.n_courses - 1)

    def _resolve(self, a: Action, load: int) -> tuple[list[Call], Call]:
        """Devuelve las llamadas a modulos y la respuesta del Gateway para una accion."""
        r, k = self.rng, a.kind
        sid = a.sid
        st_id = (sid or 0) + 1
        ins_overload = load / CAPACIDAD["inscripciones"]
        if k == "login":
            ok = r.random() > 0.03
            c = Call("auth", "POST", "/api/auth/login", 200 if ok else 401, error_type=None if ok else "CredencialesInvalidas")
            return [c], Call("gateway", "POST", "/api/auth/login", c.status, error_type=c.error_type)
        if k == "token_vencido":
            return [], Call("gateway", "GET", "/api/mi/inscripciones", 401, error_type="TokenVencido")
        if k == "prohibido":
            return [], Call("gateway", "GET", "/api/estudiantes", 403, query="pageSize=10", error_type="RolSinPermiso")
        if k == "ver_materias":
            q = f"pageNumber={r.randint(0, 4)}&pageSize=10&sortBy=name&sortDirection=ASC"
            calls = [] if r.random() < 0.8 else [Call("materias", "GET", "/api/subjects", query=q)]
            return calls, Call("gateway", "GET", "/api/materias", query=q, body=None, error_type="HIT" if not calls else "MISS")
        if k == "ver_cursos":
            q = f"status=ACTIVO&pageNumber={r.randint(0, 17)}&pageSize=20"
            return [Call("materias", "GET", "/api/courses", query=q)], Call("gateway", "GET", "/api/materias/courses", query=q)
        if k == "perfil":
            return [Call("estudiantes", "GET", f"/api/students/{st_id}")], Call("gateway", "GET", f"/api/estudiantes/{st_id}")
        if k == "subir_foto":
            return ([Call("estudiantes", "POST", f"/api/students/{st_id}/photo", body="<binario>")],
                    Call("gateway", "POST", f"/api/estudiantes/{st_id}/photo", body="<binario>"))
        if k == "contacto":
            body = {"address": f"Calle {r.randint(1, 99)} # {r.randint(1, 99)}-{r.randint(1, 99)}", "phoneOrCell": f"3{r.randint(100000000, 199999999)}",
                    "emergencyContact": "Familiar"}
            return ([Call("estudiantes", "PUT", f"/api/students/{st_id}/contact", body=body)],
                    Call("gateway", "PUT", f"/api/estudiantes/{st_id}/contact", body=body))
        if k == "descargar_pdf":
            s = r.randint(1, 50)
            return [Call("materias", "GET", f"/api/subjects/{s}/files")], Call("gateway", "GET", f"/api/materias/{s}/files")
        if k in ("mis_inscripciones", "detalle"):
            mine = list(self.enrolled[sid].keys()) if sid is not None else []
            calls = [Call("inscripciones", "GET", "/api/inscriptions", query=f"studentId={st_id}&sortBy=id&sortDirection=DESC&pageSize=20&pageNumber=0")]
            if k == "detalle":
                calls.insert(0, Call("estudiantes", "GET", f"/api/students/{st_id}"))
            for c in mine[:6]:
                calls.append(Call("materias", "GET", f"/api/courses/{c + 1}"))
                if k == "detalle":
                    calls.append(Call("materias", "GET", f"/api/docents/{self.course_docent[c]}"))
            path = "/api/mi/inscripciones" if k == "mis_inscripciones" else f"/api/estudiantes/{st_id}/detalle"
            return calls, Call("gateway", "GET", path)
        if k == "inscribir":
            return self._enroll(a, sid, st_id, ins_overload)
        if k == "cancelar":
            mine = list(self.enrolled[sid].items())
            if not mine:
                return self._resolve(Action(a.ts, a.user, a.role, "ver_cursos", sid), load)
            c, iid = r.choice(mine)
            del self.enrolled[sid][c]
            self.taken[c] = max(0, self.taken[c] - 1)
            calls = [Call("inscripciones", "GET", f"/api/inscriptions/{iid}"), Call("inscripciones", "DELETE", f"/api/inscriptions/{iid}"),
                     Call("materias", "POST", f"/api/courses/{c + 1}/release")]
            return calls, Call("gateway", "DELETE", f"/api/mi/inscripciones/{iid}")
        if k == "doc_cursos":
            did = int(a.user[3:])
            return [Call("materias", "GET", "/api/courses", query=f"docentId={did}&sortBy=id&sortDirection=DESC&pageSize=20&pageNumber=0")], Call("gateway", "GET", "/api/docente/cursos")
        if k == "doc_inscritos":
            c = r.randrange(self.n_courses)
            calls = [Call("materias", "GET", f"/api/courses/{c + 1}"),
                     Call("inscripciones", "GET", "/api/inscriptions", query=f"cursoId={c + 1}&sortBy=id&sortDirection=ASC&pageSize=20&pageNumber=0")]
            calls += [Call("estudiantes", "GET", f"/api/students/{r.randint(1, self.students)}") for _ in range(min(self.taken[c], 20))]
            return calls, Call("gateway", "GET", f"/api/docente/cursos/{c + 1}/inscritos")
        if k == "doc_nota":
            iid = r.randint(1, max(1, self.next_insc - 1))
            body = {"type": r.choice(["Parcial 1", "Parcial 2", "Quiz", "Taller", "Final"]), "value": round(r.uniform(1.5, 5.0), 1)}
            calls = [Call("inscripciones", "GET", f"/api/inscriptions/{iid}"), Call("materias", "GET", f"/api/courses/{r.randint(1, self.n_courses)}"),
                     Call("inscripciones", "POST", f"/api/inscriptions/{iid}/grades", 201, body=body)]
            return calls, Call("gateway", "POST", f"/api/docente/inscripciones/{iid}/notas", 201, body=body)
        if k == "adm_estudiantes":
            q = f"pageNumber={r.randint(0, 99)}&pageSize=10&sortBy=id&sortDirection=ASC"
            return [Call("estudiantes", "GET", "/api/students", query=q)], Call("gateway", "GET", "/api/estudiantes", query=q)
        if k == "adm_cursos":
            q = "pageNumber=0&pageSize=10&sortBy=id&sortDirection=DESC"
            return [Call("materias", "GET", "/api/courses", query=q)], Call("gateway", "GET", "/api/materias/courses", query=q)
        if k == "adm_inscripciones":
            q = f"pageNumber=0&pageSize=10&cursoId={r.randint(1, self.n_courses)}"
            return [Call("inscripciones", "GET", "/api/inscriptions", query=q)], Call("gateway", "GET", "/api/inscripciones", query=q)
        if k == "adm_editar_materia":
            s = r.randint(1, 50)
            body = {"code": f"SD-{s:03d}", "name": f"Materia {s}", "credits": r.randint(2, 4), "semester": r.randint(1, 10), "program": 8}
            return [Call("materias", "PUT", f"/api/subjects/{s}", body=body)], Call("gateway", "PUT", f"/api/materias/{s}", body=body)
        if k == "adm_crear_estudiante":
            n = r.randint(10000, 99999)
            body = {"code": f"2026{n}", "name": "Nombre", "lastName": "Apellido", "email": f"nuevo{n}@uptc.edu.co",
                    "birthYear": r.randint(1998, 2008), "entryYear": 2026, "programId": r.randint(1, 10)}
            return [Call("estudiantes", "POST", "/api/students", 201, body=body)], Call("gateway", "POST", "/api/estudiantes", 201, body=body)
        raise ValueError(k)

    def _enroll(self, a: Action, sid: int, st_id: int, overload: float):
        r = self.rng
        mine = self.enrolled[sid]
        if len(mine) >= self.target[sid] and r.random() > 0.02:
            return self._resolve(Action(a.ts, a.user, a.role, "mis_inscripciones", sid), 0)
        c = r.choice(list(mine)) if mine and r.random() < 0.02 else self._pick_course()
        body = {"cursoId": c + 1}
        inner = {"studentId": st_id, "cursoId": c + 1, "period": PERIODO}
        key = f"st{st_id}:{r.getrandbits(64):016x}"
        calls = [Call("materias", "GET", f"/api/courses/{c + 1}")]
        p503 = max(0.0, min(0.12, (overload - 1) * 0.08))
        if r.random() < p503:   # Inscripciones saturado: no alcanza a validar (sin tomar cupo)
            calls += [Call("inscripciones", "POST", "/api/inscriptions", 503, body=inner, error_type="EstudiantesNoDisponible")]
            return calls, Call("gateway", "POST", "/api/mi/inscripciones", 503, body=body, error_type="EstudiantesNoDisponible")
        ins = [Call("estudiantes", "GET", f"/api/students/{st_id}"), Call("materias", "GET", f"/api/courses/{c + 1}")]
        if c in mine:
            post = Call("inscripciones", "POST", "/api/inscriptions", 409, body=inner, error_type="YaInscrito")
            return calls + ins + [post], Call("gateway", "POST", "/api/mi/inscripciones", 409, body=body, error_type="YaInscrito")
        if self.taken[c] >= self.capacity[c]:
            ins.append(Call("materias", "POST", f"/api/courses/{c + 1}/enroll", 409, error_type="CupoAgotado"))
            post = Call("inscripciones", "POST", "/api/inscriptions", 409, body=inner, error_type="CupoAgotado")
            return calls + ins + [post], Call("gateway", "POST", "/api/mi/inscripciones", 409, body=body, error_type="CupoAgotado")
        self.taken[c] += 1
        mine[c] = self.next_insc
        self.next_insc += 1
        ins.append(Call("materias", "POST", f"/api/courses/{c + 1}/enroll"))
        post = Call("inscripciones", "POST", "/api/inscriptions", 201, body=inner)
        a.extra["key"] = key
        a.extra["double"] = r.random() < 0.04
        return calls + ins + [post], Call("gateway", "POST", "/api/mi/inscripciones", 201, body=body)

    # ------------------------------------------------------------------ escritura de las lineas
    def _emit(self, out, a: Action, calls: list[Call], gw: Call, load: int):
        r = self.rng
        trace = f"{r.getrandbits(64):016x}"
        t = a.ts.astimezone(timezone.utc)
        mult = {s: 1 + (load / CAPACIDAD[s]) ** 2 for s in CAPACIDAD}
        if gw.status in (401, 403):
            self._write(out, t + timedelta(milliseconds=r.randint(1, 4)), "gateway", trace, gw, r.randint(1, 4),
                        None if gw.status == 401 else a.user, None if gw.status == 401 else a.role, None)
            return
        clock = t
        total = 0
        key = a.extra.get("key")
        for c in calls:
            lat = max(1, int(r.lognormvariate(math.log(BASE_MS[c.service] * mult[c.service]), 0.45)))
            if c.status == 503:
                lat = r.randint(5000, 15000)   # timeout del cliente hacia el modulo saturado
            clock += timedelta(milliseconds=lat)
            total += lat
            user, role = (None, None) if c.service == "auth" and c.status != 200 else (a.user, a.role)
            self._write(out, clock, c.service, trace, c, lat, user, role,
                        key if c.service == "inscripciones" and c.method == "POST" else None)
        cache_hit = gw.error_type == "HIT"
        gw.error_type = None if gw.error_type in ("HIT", "MISS") else gw.error_type
        lat = (r.randint(2, 9) if cache_hit else total + max(1, int(r.lognormvariate(math.log(BASE_MS["gateway"] * mult["gateway"]), 0.4))))
        user = a.user if not (gw.path == "/api/auth/login" and gw.status != 200) else None
        role = a.role if user else None
        if gw.path == "/api/auth/login":
            user, role = None, None   # el Gateway no conoce al usuario en el login: lo registra Auth
        self._write(out, t + timedelta(milliseconds=lat), "gateway", trace, gw, lat, user, role, key)
        if a.extra.get("double"):   # doble clic: misma clave -> la inscripcion existente (201, sin otro cupo)
            t2 = t + timedelta(milliseconds=r.randint(150, 900))
            trace2 = f"{r.getrandbits(64):016x}"
            replay = Call("inscripciones", "POST", "/api/inscriptions", 201, body=calls[-1].body)
            self._write(out, t2 + timedelta(milliseconds=30), "inscripciones", trace2, replay, 25, a.user, a.role, key)
            self._write(out, t2 + timedelta(milliseconds=60), "gateway", trace2,
                        Call("gateway", "POST", "/api/mi/inscripciones", 201, body=gw.body), 60, a.user, a.role, key)

    def _write(self, out, ts: datetime, service: str, trace: str, c: Call, lat: int, user, role, key):
        line = {
            "ts": ts.strftime("%Y-%m-%dT%H:%M:%S.") + f"{ts.microsecond // 1000:03d}Z",
            "service": service, "instance": INSTANCIAS[service][0], "trace_id": trace,
            "method": c.method, "path": c.path, "query": c.query, "status": c.status, "latency_ms": lat,
            "user_id": user, "role": role, "idempotency_key": key, "error_type": c.error_type,
            "request_body": c.body,
        }
        out.write(json.dumps(line, ensure_ascii=False, separators=(",", ":")) + "\n")
        self.lines_total += 1
        self._day_lines += 1


def _cumsum(xs):
    s = 0.0
    for x in xs:
        s += x
        yield s


def _poisson(r: random.Random, lam: float) -> int:
    if lam <= 0:
        return 0
    if lam > 60:
        return max(0, int(round(r.gauss(lam, math.sqrt(lam)))))
    l, k, p = math.exp(-lam), 0, 1.0
    while True:
        p *= r.random()
        if p <= l:
            return k
        k += 1
