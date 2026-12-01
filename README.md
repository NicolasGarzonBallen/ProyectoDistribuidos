# Sistema académico distribuido · Proyecto final · Grupo 4 · IBM Cloud

Sistemas Distribuidos · UPTC Sogamoso. Es el sistema de los laboratorios 2 a 4 (Gateway, módulos independientes, nube, caché, archivos y autenticación) más las técnicas de **consistencia sin llaves foráneas** del proyecto final: **A1**, **A2** y la mejora **B3**. Además tiene **tres roles** con su propio menú y un **data lake en Parquet** con un semestre simulado y su analítica.

## Arquitectura

```
Navegador ──HTTPS──► frontend (nginx) ──► api-gateway (JWT + roles, CORS, caché Redis, /detalle)
                                               │ red interna (Code Engine, visibility=project)
              ┌──────────────┬─────────────────┼──────────────────┐
         auth-service   student-service   subject-service   inscription-service
           auth_db        students_db       subjects_db      inscriptions_db     ← 4 bases, sin FK entre ellas
                          bucket fotos      bucket PDFs
   los 5 servicios ──(línea JSON por petición, x-trace-id)──► datalake-collector ──► bucket logs-datalake:
                                                  year=AAAA/month=MM/day=DD/service=<servicio>/part-*.parquet
```

| Carpeta | Componente | Puerto local |
|---|---|---:|
| `frontend/` | SPA (nginx) con el CRUD completo de todos los modulos. Solo habla con el Gateway | 3000 |
| `api-gateway/` | Punto de entrada: JWT y roles, enrutamiento, caché cache-aside en Redis, composición `/detalle`, autoservicio por rol (`/api/mi`, `/api/docente`) | 8080 |
| `datalake/` | Recolector (servicio Python), política de cuerpos, compactación, subida, consultas DuckDB y simulador del semestre | 8090 |
| `analitica/` | Artefacto de analítica del semestre simulado (`analitica_semestre.html`) y sus agregados | — |
| `auth-service/` | Usuarios, BCrypt, emisión de JWT | 8084 |
| `student-service/` | Estudiantes (con estado) y fotografías (Object Storage) | 8081 |
| `subject-service/` | Materias, docentes, cursos (cupo y estado) y PDFs | 8082 |
| `inscription-service/` | Inscripciones (únicas e idempotentes), notas e historial | 8083 |
| `deploy/` | `docker-compose.yml` local, `.env.example`, scripts de IBM Cloud | — |
| `pruebas/` | Scripts de las pruebas de consistencia | — |

En IBM Cloud: **Code Engine** (6 apps), **Container Registry**, **Databases for MySQL** (1 instancia, 4 bases y 4 usuarios, endpoint privado), **Databases for Redis** y **Cloud Object Storage** (3 buckets privados: fotos, PDFs y `logs-datalake`). Son 7 apps en Code Engine con el recolector.

## Roles

| Rol | Qué puede hacer | Cómo lo garantiza el Gateway |
|---|---|---|
| **ADMIN** | Todo: CRUD de todos los módulos, usuarios, caché y data lake | Sin restricciones |
| **DOCENTE** | Ver sus cursos y sus inscritos, registrar y borrar notas (0.0 a 5.0), marcar inscripciones como completadas | Solo `/api/docente/**`. En cada petición verifica que el curso sea suyo (`docentId` del token); si no, responde 404 |
| **ESTUDIANTE** | Ver su perfil, actualizar su contacto y su foto, inscribirse y cancelar sus inscripciones, ver sus notas y promedio, catálogo y `/detalle` | Solo `/api/estudiantes/{suId}/**` y `/api/mi/**`. El `studentId` sale del token, nunca del cuerpo |

- Todos los roles leen el catálogo (`GET /api/materias/**`), menos `/api/materias/docents` (salarios: solo ADMIN).
- Todos pueden ver su sesión y cambiar su propia contraseña (`PUT /api/auth/me/password`, exige la actual).
- El ADMIN restablece contraseñas y elimina usuarios; no puede eliminarse a sí mismo ni al último ADMIN (409).
- La inscripción del estudiante pasa por las mismas garantías de A2 (cupo atómico, unicidad e idempotencia). Su `Idempotency-Key` se aísla con el prefijo del estudiante, así nadie puede repetir la clave de otro.

## Data lake

Cada petición que atiende el sistema, en cualquiera de los cinco servicios, queda en archivos **Parquet** sin datos sensibles. Están en un bucket privado y organizados por `year=/month=/day=/service=`, en UTC. Sigue la guía del docente *Guardar las transacciones del back en Parquet*.

- **Middleware** (`DataLakeLogFilter`, igual en los 5 servicios Java): al terminar de responder emite una línea JSON con `ts`, `service`, `instance`, `trace_id`, `method`, `path`, `query`, `status`, `latency_ms`, `user_id`, `role`, `idempotency_key`, `error_type` y `request_body`. Si registrar falla, la petición no se entera.
- **Trazabilidad:** el Gateway crea el `trace_id`, lo devuelve en `x-trace-id` y lo reenvía en cada llamada a un módulo. Inscripciones también lo reenvía a Estudiantes y Materias. Con un solo id se reconstruye el recorrido completo.
- **Recolector** (`datalake/service.py`, app privada): recibe las líneas en su `raw/` local, que nunca se sube. Cada minuto las valida y las limpia con `redaction_policy.json`: solo los campos permitidos por endpoint, nunca contraseñas, tokens, correos, documentos ni teléfonos, y el usuario como hash. Luego escribe Parquet, sube al bucket cada 5 minutos y compacta cada día.
- **Bucket:** privado, con retención de 30 días para los datos reales. Solo el recolector escribe; los analistas tienen permiso de solo lectura.
- **Consultas** (DuckDB): rutas más usadas, embudo, recorrido de un `trace_id`, privacidad (debe dar 0), último cupo e idempotencia. Se ejecutan con `python datalake/queries.py` o desde la pantalla *Data lake* del frontend (solo ADMIN).
- **Semestre simulado:** 181 días y 3000 estudiantes con calendario académico y picos de inscripción. Pasa por el mismo `collector.py` y se guarda aparte, en `simulado/`.
- **Analítica:** [analitica/analitica_semestre.html](analitica/analitica_semestre.html), con seis vistas y hallazgos con recomendaciones calculados desde las consultas.

Supuestos de la simulación: `datalake/sim_engine.py` y `datalake/generate_semestre.py`. Política de cuerpos: `datalake/redaction_policy.json`.

## Ejecutar en local

```powershell
cd deploy
copy .env.example .env
docker compose up --build -d
.\scripts\seed-demo.ps1 -Gateway http://localhost:8080 -Password 'Admin2026!'
```

- Frontend: http://localhost:3000.
- Usuarios: `admin / Admin2026!`, `docente / Docente2026!` (docente 1) y `estudiante / Estudiante2026!` (estudiante 1).
- Data lake local: bucket `logs-datalake` en SeaweedFS, recolector en el contenedor `datalake-collector`.

Los módulos tardan uno o dos minutos en arrancar.

## Pruebas de consistencia

```powershell
node pruebas/pruebas_consistencia.mjs http://localhost:8080 'Admin2026!' todas     # A1, A2 y B3
python pruebas/prueba_ultimo_cupo.py http://localhost:8080 'Admin2026!'          # A2: 20 solicitudes simultáneas
.\deploy\scripts\medir-cache.ps1 -Password 'Admin2026!'                          # tiempos con y sin caché, hit ratio
node pruebas/generar_logs.mjs http://localhost:8080 'Admin2026!' 1000 10           # tráfico real para el data lake
python datalake/queries.py --root datalake_sim                                    # consultas sobre el semestre simulado
```

Contra la nube se usa la URL HTTPS del Gateway en lugar de `http://localhost:8080`.

## Seguridad
- Ningún secreto está en git ni en las imágenes. Los `.env` están ignorados; en IBM, los valores van en los secretos de Code Engine (uno por app).
- Solo el frontend y el Gateway son públicos.
- Sin token: 401. Rol sin permiso: 403. El ESTUDIANTE solo puede leer el catálogo y sus propios datos.
