"""
Prueba A2 (guia de consistencia): 20 solicitudes SIMULTANEAS a un curso con 1 cupo.
Esperado: 1 respuesta 201 y 19 con 409; el cupo nunca queda negativo ni por encima de la capacidad.

Uso (solo biblioteca estandar de Python 3.8+):
    python pruebas/prueba_ultimo_cupo.py https://api-gateway.xxxx.us-south.codeengine.appdomain.cloud CLAVE_ADMIN
"""
import json
import sys
import time
import uuid
import urllib.error
import urllib.request
from collections import Counter
from concurrent.futures import ThreadPoolExecutor

if len(sys.argv) < 3:
    sys.exit("Uso: python pruebas/prueba_ultimo_cupo.py <URL_GATEWAY> <CLAVE_ADMIN>")
GW, PASSWORD = sys.argv[1].rstrip("/"), sys.argv[2]
SOLICITUDES = 20


def call(method, path, body=None, token=None, headers=None):
    h = dict(headers or {})
    if token:
        h["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        h["Content-Type"] = "application/json"
        data = json.dumps(body).encode()
    req = urllib.request.Request(GW + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=60) as res:
            return res.status, json.loads(res.read() or b"null")
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw or b"null")
        except ValueError:
            return e.code, raw.decode(errors="replace")


status, login = call("POST", "/api/auth/login", {"username": "admin", "password": PASSWORD})
if status != 200:
    sys.exit(f"Login fallo ({status}): {login}")
token = login["accessToken"]

_, docents = call("GET", "/api/materias/docents?pageSize=5", token=token)
_, subjects = call("GET", "/api/materias?pageSize=5", token=token, headers={"X-Cache-Bypass": "true"})
status, curso = call("POST", "/api/materias/courses", {
    "name": "Prueba ultimo cupo (py) " + time.strftime("%H%M%S"), "period": "2026-2", "schedule": "Prueba",
    "capacity": 1, "subjectId": subjects["content"][0]["id"], "docentId": docents["content"][0]["id"],
}, token=token)
if status != 201:
    sys.exit(f"No se pudo crear el curso ({status}): {curso}")
print(f"Curso {curso['id']} creado con 1 cupo. Enviando {SOLICITUDES} solicitudes simultaneas...")

base = 100 + int(time.time()) % 800  # estudiantes distintos en cada corrida


def inscribir(i):
    return call("POST", "/api/inscripciones", {"studentId": base + i, "cursoId": curso["id"], "period": "2026-2"},
                token=token, headers={"Idempotency-Key": str(uuid.uuid4())})[0]


with ThreadPoolExecutor(max_workers=SOLICITUDES) as pool:
    codigos = Counter(pool.map(inscribir, range(SOLICITUDES)))

_, despues = call("GET", f"/api/materias/courses/{curso['id']}", token=token)
print("Respuestas por codigo:", dict(codigos))
print(f"Cupos tomados: {despues['enrolledCount']} de {despues['capacity']} (disponibles: {despues['availableSlots']})")
ok = codigos.get(201) == 1 and codigos.get(409) == SOLICITUDES - 1 and despues["enrolledCount"] == 1
print("RESULTADO:", "OK - 1 creada y 19 con 409; el cupo nunca quedo negativo" if ok else "FALLA")
sys.exit(0 if ok else 1)
