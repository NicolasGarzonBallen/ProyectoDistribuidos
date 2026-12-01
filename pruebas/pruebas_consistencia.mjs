// Pruebas de consistencia del proyecto final (guia "Consistencia en el proyecto final", seccion 4).
// Corre contra el sistema DESPLEGADO, siempre a traves del Gateway (como un cliente real).
//
//   node pruebas/pruebas_consistencia.mjs <URL_GATEWAY> <CLAVE_ADMIN> [a1|a2|b3|todas]
//   node pruebas/pruebas_consistencia.mjs https://api-gateway.xxxx.us-south.codeengine.appdomain.cloud 'clave' todas
//
// Requiere Node 18+ (usa fetch). No necesita instalar nada.

const [, , gatewayArg, password, which = "todas"] = process.argv;
if (!gatewayArg || !password) {
  console.error("Uso: node pruebas/pruebas_consistencia.mjs <URL_GATEWAY> <CLAVE_ADMIN> [a1|a2|b3|todas]");
  process.exit(1);
}
const GW = gatewayArg.replace(/\/$/, "");
const results = [];
let token;

// ---------------- utilidades ----------------
function check(prueba, descripcion, ok, detalle = "") {
  results.push({ prueba, descripcion, ok, detalle });
  console.log(`  ${ok ? "OK   " : "FALLA"}  ${descripcion}${detalle ? "  ->  " + detalle : ""}`);
}

async function call(method, path, { body, headers = {} } = {}) {
  const h = { ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  if (body !== undefined) h["Content-Type"] = "application/json";
  const start = performance.now();
  const res = await fetch(GW + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body) });
  const ms = Math.round(performance.now() - start);
  const text = await res.text();
  let data = text;
  try { data = text ? JSON.parse(text) : null; } catch { /* texto plano */ }
  return { status: res.status, data, headers: res.headers, ms };
}

const sleep = ms => new Promise(r => setTimeout(r, ms));
const stamp = new Date().toISOString().slice(11, 19).replace(/:/g, "");
const uuid = () => crypto.randomUUID();

async function login() {
  for (let i = 1; i <= 24; i++) {
    try {
      const r = await call("POST", "/api/auth/login", { body: { username: "admin", password } });
      if (r.status === 200) { token = r.data.accessToken; return; }
      if (r.status === 401) throw new Error("Usuario o clave de admin incorrectos");
      console.log(`  Gateway aun no listo (${r.status}), reintento ${i}/24...`);
    } catch (e) {
      if (e.message.includes("incorrectos")) throw e;
      console.log(`  Gateway no responde (${e.message}), reintento ${i}/24...`);
    }
    await sleep(5000);
  }
  throw new Error("El Gateway no respondio");
}

async function newCourse(nombre, capacity) {
  const docents = await call("GET", "/api/materias/docents?pageSize=5");
  const subjects = await call("GET", "/api/materias?pageSize=5", { headers: { "X-Cache-Bypass": "true" } });
  if (!docents.data?.content?.length) throw new Error("No hay docentes: ejecute primero deploy/scripts/seed-demo.ps1");
  const r = await call("POST", "/api/materias/courses", { body: {
    name: `${nombre} ${stamp}`, period: "2026-2", schedule: "Prueba", capacity,
    subjectId: subjects.data.content[0].id, docentId: docents.data.content[0].id } });
  if (r.status !== 201) throw new Error(`No se pudo crear el curso de prueba (${r.status}): ${JSON.stringify(r.data)}`);
  return r.data;
}

function inscribir(studentId, cursoId, key = uuid()) {
  return call("POST", "/api/inscripciones", { body: { studentId, cursoId, period: "2026-2" }, headers: { "Idempotency-Key": key } });
}

// Estudiantes distintos por corrida para que la restriccion unica no interfiera entre ejecuciones
const base = 100 + (Number(stamp) % 800);

// ---------------- A2: ultimo cupo, restriccion unica e idempotencia ----------------
async function pruebaA2() {
  console.log("\n[A2] Cupo atomico: 20 solicitudes simultaneas a un curso con 1 cupo");
  const curso = await newCourse("Prueba ultimo cupo", 1);
  const respuestas = await Promise.all(Array.from({ length: 20 }, (_, i) => inscribir(base + i, curso.id)));
  const conteo = respuestas.reduce((acc, r) => ((acc[r.status] = (acc[r.status] || 0) + 1), acc), {});
  const despues = await call("GET", `/api/materias/courses/${curso.id}`);
  console.log(`  Curso ${curso.id}: respuestas ${JSON.stringify(conteo)}; cupos ${despues.data.enrolledCount}/${despues.data.capacity}`);
  check("A2", "Exactamente 1 inscripcion creada (201)", conteo[201] === 1, `201 x ${conteo[201] || 0}`);
  check("A2", "Las otras 19 rechazadas con 409", conteo[409] === 19, `409 x ${conteo[409] || 0}`);
  check("A2", "El cupo nunca supera la capacidad ni queda negativo",
    despues.data.enrolledCount === 1 && despues.data.availableSlots === 0,
    `tomados=${despues.data.enrolledCount}, disponibles=${despues.data.availableSlots}`);

  console.log("\n[A2] Idempotency-Key: repetir la misma solicitud no duplica");
  const curso2 = await newCourse("Prueba idempotencia", 5);
  const key = uuid();
  const r1 = await inscribir(base + 30, curso2.id, key);
  const r2 = await inscribir(base + 30, curso2.id, key);
  const lista = await call("GET", `/api/inscripciones?cursoId=${curso2.id}&pageSize=5`);
  const c2 = await call("GET", `/api/materias/courses/${curso2.id}`);
  check("A2", "Primera solicitud crea la inscripcion (201)", r1.status === 201, `id=${r1.data?.id}`);
  check("A2", "La repeticion devuelve la MISMA inscripcion", r2.data?.id === r1.data?.id && r2.headers.get("Idempotent-Replayed") === "true",
    `id=${r2.data?.id}, Idempotent-Replayed=${r2.headers.get("Idempotent-Replayed")}`);
  check("A2", "Solo existe 1 inscripcion y se tomo 1 cupo", lista.data.totalElements === 1 && c2.data.enrolledCount === 1,
    `inscripciones=${lista.data.totalElements}, cupos tomados=${c2.data.enrolledCount}`);
  const r3 = await inscribir(base + 30, curso2.id);
  check("A2", "Mismo estudiante y curso con otra clave -> 409 (restriccion unica)", r3.status === 409, `${r3.status} ${r3.data?.error || ""}`);
  return curso2;
}

// ---------------- A1: estados en lugar de borrar ----------------
async function pruebaA1(cursoConInscripcion) {
  console.log("\n[A1] 'Borrar' un curso con inscripciones y luego intentar inscribir a el");
  const curso = cursoConInscripcion || (await (async () => {
    const c = await newCourse("Prueba estados", 5);
    await inscribir(base + 40, c.id);
    return c;
  })());
  const antes = await call("GET", `/api/inscripciones?cursoId=${curso.id}&pageSize=5`);
  const del = await call("DELETE", `/api/materias/courses/${curso.id}`);
  const getCurso = await call("GET", `/api/materias/courses/${curso.id}`);
  const despues = await call("GET", `/api/inscripciones?cursoId=${curso.id}&pageSize=5`);
  check("A1", "DELETE del curso responde 200 y lo deja INACTIVO (no lo borra)", del.status === 200 && del.data?.status === "INACTIVO",
    `${del.status} estado=${del.data?.status}`);
  check("A1", "El curso sigue existiendo (GET 200)", getCurso.status === 200, `estado=${getCurso.data?.status}`);
  check("A1", "Nada huerfano: sus inscripciones siguen y apuntan a un curso que existe",
    despues.data.totalElements === antes.data.totalElements && antes.data.totalElements > 0, `inscripciones=${despues.data.totalElements}`);
  const nueva = await inscribir(base + 41, curso.id);
  check("A1", "Inscribir a un curso INACTIVO -> 422", nueva.status === 422, `${nueva.status} ${nueva.data?.error || ""}`);

  console.log("\n[A1] 'Borrar' un estudiante y luego intentar inscribirlo");
  const curso3 = await newCourse("Prueba estudiante inactivo", 5);
  const est = base + 50;
  const delEst = await call("DELETE", `/api/estudiantes/${est}`);
  const ins = await inscribir(est, curso3.id);
  await call("POST", `/api/estudiantes/${est}/activate`);
  check("A1", "DELETE del estudiante lo deja INACTIVO", delEst.status === 200 && delEst.data?.status === "INACTIVO", `${delEst.status}`);
  check("A1", "Inscribir a un estudiante INACTIVO -> 422", ins.status === 422, `${ins.status} ${ins.data?.error || ""}`);
  const noExiste = await inscribir(99999999, curso3.id);
  check("A1", "Estudiante inexistente -> 422 (nunca 500)", noExiste.status === 422, `${noExiste.status}`);
}

// ---------------- B3: invalidar bien el cache ----------------
async function pruebaB3() {
  console.log("\n[B3] Leer, modificar y leer de nuevo");
  const lista = await call("GET", "/api/materias?pageSize=5&sortBy=id", { headers: { "X-Cache-Bypass": "true" } });
  const materia = lista.data.content[0];
  const path = `/api/materias/${materia.id}`;
  const original = materia.name.replace(/ \(v\d+\)$/, "");
  const put = name => call("PUT", path, { body: { code: materia.code, name, credits: materia.credits, semester: materia.semester, program: materia.program } });

  await call("GET", path);                                   // calienta
  const hit = await call("GET", path);
  check("B3", "Segunda lectura sale del cache (HIT)", hit.headers.get("X-Cache") === "HIT", `X-Cache=${hit.headers.get("X-Cache")}`);
  const nombre1 = `${original} (v1)`;
  await put(nombre1);
  const tras = await call("GET", path);
  check("B3", "Despues de modificar NO se sirve el dato viejo", tras.data.name === nombre1 && tras.headers.get("X-Cache") === "MISS",
    `X-Cache=${tras.headers.get("X-Cache")}, nombre="${tras.data.name}"`);
  await call("GET", path);                                   // queda cacheado nombre1

  console.log("\n[B3] Con Redis caido al modificar (caida simulada en el Gateway)");
  await call("POST", "/api/cache/simulate-outage?seconds=60");
  const nombre2 = `${original} (v2)`;
  const putCaido = await put(nombre2);
  const durante = await call("GET", path);
  const stats1 = await call("GET", "/api/cache/stats");
  check("B3", "Con Redis caido la escritura funciona", putCaido.status === 200, `${putCaido.status}`);
  check("B3", "Con Redis caido la lectura va al modulo y trae el dato nuevo",
    durante.data.name === nombre2 && durante.headers.get("X-Cache-Detail") === "redis-unavailable",
    `nombre="${durante.data.name}", X-Cache-Detail=${durante.headers.get("X-Cache-Detail")}`);
  check("B3", "La invalidacion perdida queda registrada (log y contador)", stats1.data.lostInvalidations >= 1,
    `lostInvalidations=${stats1.data.lostInvalidations}, pendientes=${JSON.stringify(stats1.data.pendingInvalidations)}`);
  await call("POST", "/api/cache/simulate-outage?seconds=0");
  const despues = await call("GET", path);
  const stats2 = await call("GET", "/api/cache/stats");
  check("B3", "Al volver Redis NO se sirve el dato viejo que quedo en cache", despues.data.name === nombre2,
    `X-Cache=${despues.headers.get("X-Cache")}, nombre="${despues.data.name}" (el viejo era "${nombre1}")`);
  check("B3", "La invalidacion pendiente se aplico al volver Redis", stats2.data.recoveredInvalidations >= 1,
    `recoveredInvalidations=${stats2.data.recoveredInvalidations}, TTL=${stats2.data.ttlSeconds}s`);
  await put(original);                                       // deja la materia como estaba
}

// ---------------- main ----------------
try {
  console.log(`Gateway: ${GW}`);
  await login();
  let curso2;
  if (which === "a2" || which === "todas") curso2 = await pruebaA2();
  if (which === "a1" || which === "todas") await pruebaA1(curso2);
  if (which === "b3" || which === "todas") await pruebaB3();
} catch (e) {
  console.error("\nERROR:", e.message);
  process.exitCode = 1;
}
const fallas = results.filter(r => !r.ok).length;
console.log(`\nResumen: ${results.length - fallas}/${results.length} comprobaciones OK${fallas ? ` (${fallas} fallaron)` : ""}`);
if (fallas) process.exitCode = 1;
