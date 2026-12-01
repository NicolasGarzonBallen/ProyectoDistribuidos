// Genera trafico REAL y variado contra el Gateway para poblar el data lake y medir el rendimiento.
// Cada peticion deja una linea por servicio en el data lake (Parquet en year=/month=/day=/service=).
//
// Uso:
//   node pruebas/generar_logs.mjs <GATEWAY> <CLAVE_ADMIN> [total=1000] [concurrencia=10]
//        [--docente usuario:clave] [--estudiante usuario:clave]
// Ejemplo (nube):
//   node pruebas/generar_logs.mjs https://api-gateway.xxxx.us-south.codeengine.appdomain.cloud 'ClaveAdmin' 1000 10 --docente docente:ClaveDoc --estudiante estudiante:ClaveEst
//
// Mezcla (aprox.): 40% ADMIN, 25% ESTUDIANTE, 20% DOCENTE, 15% casos de error esperados
// (sin token 401, rol sin permiso 403, login fallido, recurso inexistente 404, sin cupo 409).
// Crea un curso de prueba "Carga data lake" del docente para las inscripciones y notas.
const args = process.argv.slice(2);
const opt = name => { const i = args.indexOf("--" + name); return i >= 0 ? args[i + 1] : null; };
const pos = args.filter((a, i) => !a.startsWith("--") && !(i > 0 && args[i - 1].startsWith("--")));
const GW = (pos[0] || "http://localhost:8080").replace(/\/$/, "");
const ADMIN_PASS = pos[1] || "Admin2026!";
const TOTAL = Number(pos[2] || 1000);
const CONC = Number(pos[3] || 10);
const [docUser, docPass] = (opt("docente") || "docente:Docente2026!").split(":");
const [estUser, estPass] = (opt("estudiante") || "estudiante:Estudiante2026!").split(":");

const lat = [];
const byStatus = {};
let done = 0;

async function call(token, method, path, body, headers = {}) {
  const h = { ...headers };
  if (token) h.Authorization = "Bearer " + token;
  if (body !== undefined) h["Content-Type"] = "application/json";
  const t0 = performance.now();
  let status = 0, data = null;
  try {
    const r = await fetch(GW + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body) });
    status = r.status;
    const txt = await r.text();
    try { data = JSON.parse(txt); } catch { data = txt; }
  } catch (e) {
    status = 0;
  }
  lat.push(performance.now() - t0);
  byStatus[status] = (byStatus[status] || 0) + 1;
  done++;
  return { status, data };
}

async function login(u, p) {
  const r = await fetch(GW + "/api/auth/login", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ username: u, password: p }) });
  if (!r.ok) throw new Error(`login ${u} -> ${r.status}`);
  return r.json();
}

const pick = a => a[Math.floor(Math.random() * a.length)];
const rnd = (a, b) => a + Math.floor(Math.random() * (b - a + 1));

console.log(`Gateway ${GW} · ${TOTAL} peticiones · concurrencia ${CONC}`);
const admin = await login("admin", ADMIN_PASS);
let doc = null, est = null;
try { doc = await login(docUser, docPass); } catch (e) { console.log("Aviso: sin usuario DOCENTE (" + e.message + ")"); }
try { est = await login(estUser, estPass); } catch (e) { console.log("Aviso: sin usuario ESTUDIANTE (" + e.message + ")"); }

// Curso de prueba del docente (cupo 25): las inscripciones dan 201 hasta llenarse y luego 409
const subjects = (await call(admin.accessToken, "GET", "/api/materias?pageSize=20")).data.content;
const docentId = doc?.docentId || (await call(admin.accessToken, "GET", "/api/materias/docents?pageSize=1")).data.content[0].id;
const stamp = new Date().toISOString().slice(0, 16);
const course = (await call(admin.accessToken, "POST", "/api/materias/courses", {
  name: "Carga data lake " + stamp, period: "2026-2", schedule: "Sabado 8:00-12:00", capacity: 25,
  subjectId: subjects[0].id, docentId
})).data;
console.log(`Curso de prueba ${course.id} (cupo 25) del docente ${docentId}`);
const myInsc = [];

const A = admin.accessToken, D = doc?.accessToken, E = est?.accessToken;
const scenarios = [
  // ADMIN (40%)
  [8, () => call(A, "GET", `/api/estudiantes?pageSize=10&pageNumber=${rnd(0, 20)}&sortBy=${pick(["id", "name", "lastName"])}`)],
  [5, () => call(A, "GET", `/api/estudiantes/${rnd(1, 1000)}`)],
  [6, () => call(A, "GET", `/api/materias?pageSize=10&pageNumber=${rnd(0, 2)}&sortBy=name`)],
  [4, () => call(A, "GET", "/api/materias/courses?pageSize=10&status=ACTIVO")],
  [4, () => call(A, "GET", `/api/inscripciones?pageSize=10&cursoId=${course.id}`)],
  [3, () => call(A, "GET", `/api/estudiantes/${rnd(1, 50)}/detalle`)],
  [3, async () => {       // inscripcion: 201 mientras haya cupo, luego 409; a veces se repite la clave (idempotencia)
    const key = crypto.randomUUID();
    const body = { studentId: rnd(2, 1000), cursoId: course.id, period: "2026-2" };
    const r = await call(A, "POST", "/api/inscripciones", body, { "Idempotency-Key": key });
    if (r.status === 201) { myInsc.push(r.data.id); if (Math.random() < 0.3) await call(A, "POST", "/api/inscripciones", body, { "Idempotency-Key": key }); }
    return r;
  }],
  [1, () => call(A, "PUT", `/api/materias/${subjects[1].id}`, { ...subjects[1], credits: subjects[1].credits })],  // invalida cache
  [2, () => call(A, "GET", "/api/cache/stats")],
  [2, () => call(A, "GET", "/api/datalake/estado")],
  [1, async () => myInsc.length > 3 ? call(A, "DELETE", `/api/inscripciones/${myInsc.shift()}`) : call(A, "GET", "/api/auth/users")],
  // ESTUDIANTE (25%)
  [5, () => E ? call(E, "GET", `/api/estudiantes/${est.studentId}`) : null],
  [5, () => E ? call(E, "GET", "/api/mi/inscripciones") : null],
  [6, () => E ? call(E, "GET", `/api/materias?pageSize=10&pageNumber=${rnd(0, 2)}&sortBy=name`) : null],
  [4, () => E ? call(E, "GET", "/api/materias/courses?status=ACTIVO&pageSize=10") : null],
  [3, () => E ? call(E, "GET", `/api/estudiantes/${est.studentId}/detalle`) : null],
  [2, () => E ? call(E, "GET", "/api/auth/me") : null],
  // DOCENTE (20%)
  [6, () => D ? call(D, "GET", "/api/docente/cursos") : null],
  [6, () => D ? call(D, "GET", `/api/docente/cursos/${course.id}/inscritos`) : null],
  [4, () => D && myInsc.length ? call(D, "POST", `/api/docente/inscripciones/${pick(myInsc)}/notas`, { type: pick(["Parcial 1", "Parcial 2", "Quiz", "Taller"]), value: rnd(20, 50) / 10 }) : null],
  [4, () => D ? call(D, "GET", `/api/materias?pageSize=10&sortBy=name`) : null],
  // Errores esperados (15%)
  [3, () => call(null, "GET", "/api/estudiantes?pageSize=5")],                                   // 401 sin token
  [3, () => E ? call(E, "GET", `/api/estudiantes/${rnd(500, 1000)}`) : null],                   // 403 otro estudiante
  [2, () => D ? call(D, "GET", "/api/estudiantes?pageSize=5") : null],                          // 403 docente fuera de su alcance
  [2, () => call(null, "POST", "/api/auth/login", { username: "admin", password: "incorrecta" })], // 401 login fallido
  [2, () => call(A, "GET", `/api/inscripciones/${rnd(900000, 999999)}`)],                       // 404
  [3, () => call(A, "POST", "/api/inscripciones", { studentId: 1, cursoId: course.id, period: "2026-2" }, { "Idempotency-Key": crypto.randomUUID() })] // 201 una vez, luego 409
];
const weights = scenarios.reduce((a, [w]) => a + w, 0);
const choose = () => { let x = Math.random() * weights; for (const [w, f] of scenarios) { if ((x -= w) < 0) return f; } return scenarios[0][1]; };

const start = performance.now();
let progress = 0;
async function worker() {
  while (done < TOTAL) {
    const r = choose()();
    if (r) await r;
    if (done - progress >= 100) { progress = done - (done % 100); process.stdout.write(`  ${progress} peticiones...\n`); }
  }
}
await Promise.all(Array.from({ length: CONC }, worker));
const secs = (performance.now() - start) / 1000;

lat.sort((a, b) => a - b);
const q = p => Math.round(lat[Math.min(lat.length - 1, Math.ceil(p * lat.length) - 1)]);
console.log(`\n=== Lado cliente: ${done} peticiones en ${secs.toFixed(1)} s (${(done / secs).toFixed(1)} req/s) ===`);
console.log(`Latencia p50 ${q(0.5)} ms · p95 ${q(0.95)} ms · p99 ${q(0.99)} ms · max ${Math.round(lat[lat.length - 1])} ms`);
console.log("Codigos:", JSON.stringify(byStatus));

// Procesar ya el data lake (recolector: RAW -> Parquet -> bucket) y leer las consultas con DuckDB
await new Promise(r => setTimeout(r, 4000));   // los modulos envian sus lineas en lotes cada 2 s
const proc = await call(A, "POST", "/api/datalake/procesar");
console.log("\nData lake procesado:", JSON.stringify(proc.data));
for (const q of ["q4", "q2", "q1"]) {
  const r = (await call(A, "GET", "/api/datalake/consulta/" + q)).data;
  if (!r || !r.filas) { console.log(q, "sin respuesta del data lake"); continue; }
  console.log(`\n=== ${q} · ${r.titulo}`);
  console.table(r.filas.slice(0, 10).map(f => Object.fromEntries(r.columnas.map((c, i) => [c, f[i]]))));
}
console.log(`Curso de prueba: ${course.id}. Puede desactivarlo desde Cursos al terminar.`);
