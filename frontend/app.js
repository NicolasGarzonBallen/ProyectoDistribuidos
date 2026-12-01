// Frontend del sistema academico. Habla UNICAMENTE con el API Gateway.
// Tres roles, cada uno con su menu:
//  - ADMIN: CRUD completo de Estudiantes (contacto, documentos, foto), Programas, Materias (PDFs), Docentes,
//    Cursos, Inscripciones (notas e historial), Usuarios, Detalle, Cache y Data lake.
//  - DOCENTE: sus cursos, sus inscritos, registro de notas y cierre de inscripciones.
//  - ESTUDIANTE: su perfil (contacto y foto), inscribirse/cancelar, sus notas y promedio, catalogo y detalle.
const API = (window.APP_CONFIG && window.APP_CONFIG.API_BASE_URL || "").replace(/\/$/, "");
const view = document.getElementById("view");
let session = null;
try { session = JSON.parse(localStorage.getItem("lab-session") || "null"); } catch (_) { session = null; }

document.getElementById("api-url").textContent = API;
document.getElementById("logout").onclick = () => logout();
window.addEventListener("hashchange", render);

// =====================================================================
// Utilidades
// =====================================================================
function esc(v) {
  return String(v ?? "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
}

function toast(message, type = "error") {
  const t = document.getElementById("toast");
  t.textContent = message;
  t.className = type;
  t.hidden = false;
  clearTimeout(t._timer);
  t._timer = setTimeout(() => (t.hidden = true), 5000);
}

const isAdmin = () => session && session.role === "ADMIN";
const go = hash => { location.hash = hash; };

function errorText(r) {
  const d = r.data;
  if (d && typeof d === "object") return d.mensaje || d.error || JSON.stringify(d);
  return d || "";
}

/** Llama al Gateway con el token. Devuelve {ok, status, data, headers, ms}. */
async function api(path, options = {}) {
  const headers = Object.assign({}, options.headers || {});
  if (session) headers["Authorization"] = "Bearer " + session.accessToken;
  let body = options.body;
  if (options.json !== undefined) {
    headers["Content-Type"] = "application/json";
    body = JSON.stringify(options.json);
  }
  const start = performance.now();
  let res;
  try {
    res = await fetch(API + path, { method: options.method || "GET", headers, body });
  } catch (e) {
    toast("No se pudo contactar al Gateway: " + e.message);
    return { ok: false, status: 0, data: null, headers: new Headers(), ms: 0 };
  }
  const ms = Math.round(performance.now() - start);
  const text = await res.text();
  let data = text;
  try { data = text ? JSON.parse(text) : null; } catch (_) { /* texto plano */ }
  const r = { ok: res.ok, status: res.status, data, headers: res.headers, ms };

  if (res.status === 401 && session && path !== "/api/auth/login") {
    toast("Sesion vencida o token invalido (401). Inicie sesion de nuevo.");
    logout();
  } else if (!res.ok && !options.quiet) {
    toast(`${res.status}: ${errorText(r) || res.statusText}`);
  }
  return r;
}

/** Recorre todas las paginas de un listado paginado (los modulos limitan pageSize a 20). */
async function fetchAll(path, maxPages = 10) {
  const sep = path.includes("?") ? "&" : "?";
  let all = [];
  for (let p = 0; p < maxPages; p++) {
    const r = await api(`${path}${sep}pageNumber=${p}&pageSize=20`, { quiet: true });
    if (!r.ok) break;
    all = all.concat(r.data.content);
    if (!r.data.hasNext) break;
  }
  return all;
}

function badge(value) {
  return value ? `<span class="badge ${esc(value)}">${esc(value)}</span>` : "";
}

function cacheBadge(r) {
  const c = r.headers.get("X-Cache");
  if (!c) return "";
  const detail = r.headers.get("X-Cache-Detail");
  return `<span class="badge ${esc(c)}">X-Cache: ${esc(c)}</span>
          <span class="muted">${r.ms} ms en el navegador · ${esc(r.headers.get("X-Response-Time-Ms") || "?")} ms en el Gateway
          ${detail ? " · " + esc(detail) : ""}</span>`;
}

function photoTag(url, big = false) {
  return url
    ? `<img class="photo ${big ? "big" : ""}" src="${esc(url)}" alt="foto">`
    : `<span class="photo ${big ? "big" : ""}" title="Sin foto"></span>`;
}

function pickFile(accept) {
  return new Promise(resolve => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = accept;
    input.onchange = () => resolve(input.files[0] || null);
    input.click();
  });
}

function pager(page, onGo) {
  const id = "pg" + Math.random().toString(36).slice(2, 8);
  setTimeout(() => {
    const prev = document.getElementById(id + "p"), next = document.getElementById(id + "n");
    if (prev) prev.onclick = () => onGo(page.pageNumber - 1);
    if (next) next.onclick = () => onGo(page.pageNumber + 1);
  });
  return `<div class="toolbar">
    <button class="secondary small" id="${id}p" ${page.hasPrevious ? "" : "disabled"}>&laquo; Anterior</button>
    <span class="muted">Pagina ${page.pageNumber + 1} de ${Math.max(page.totalPages, 1)} · ${page.totalElements} registros</span>
    <button class="secondary small" id="${id}n" ${page.hasNext ? "" : "disabled"}>Siguiente &raquo;</button>
  </div>`;
}

/** Enlaza los botones con data-act="accion" y data-id a un manejador. */
function bindActions(root, handlers) {
  root.querySelectorAll("[data-act]").forEach(b => {
    const h = handlers[b.dataset.act];
    if (h) b.onclick = () => h(b.dataset.id, b);
  });
}

function table(columns, rows, emptyText = "Sin registros.") {
  if (!rows.length) return `<p class="empty">${emptyText}</p>`;
  return `<div class="table-wrap"><table>
    <thead><tr>${columns.map(c => `<th>${c}</th>`).join("")}</tr></thead>
    <tbody>${rows.join("")}</tbody></table></div>`;
}

// ---------------------------------------------------------------------
// Formulario en dialogo (crear / editar cualquier recurso)
//   fields: [{ name, label, type: text|number|email|select|textarea|password, options, required, min, max, step, wide, hint }]
// ---------------------------------------------------------------------
function formDialog({ title, fields, values = {}, submit = "Guardar", hint = "" }) {
  const dlg = document.getElementById("dlg");
  document.getElementById("dlg-title").textContent = title;
  document.getElementById("dlg-hint").textContent = hint;
  document.getElementById("dlg-ok").textContent = submit;
  document.getElementById("dlg-fields").innerHTML = fields.map(f => {
    const v = values[f.name] ?? f.default ?? "";
    const req = f.required ? "required" : "";
    const attrs = `name="${f.name}" id="f-${f.name}" ${req} ${f.min !== undefined ? `min="${f.min}"` : ""} ${f.max !== undefined ? `max="${f.max}"` : ""} ${f.step ? `step="${f.step}"` : ""}`;
    let input;
    if (f.type === "select") {
      input = `<select ${attrs}>${(f.options || []).map(o =>
        `<option value="${esc(o.value)}" ${String(o.value) === String(v) ? "selected" : ""}>${esc(o.label)}</option>`).join("")}</select>`;
    } else if (f.type === "textarea") {
      input = `<textarea ${attrs}>${esc(v)}</textarea>`;
    } else {
      input = `<input type="${f.type || "text"}" ${attrs} value="${esc(v)}">`;
    }
    return `<div class="${f.wide ? "wide" : ""}"><label for="f-${f.name}">${esc(f.label)}${f.required ? " *" : ""}</label>${input}
      ${f.hint ? `<div class="muted">${esc(f.hint)}</div>` : ""}</div>`;
  }).join("");

  return new Promise(resolve => {
    const form = document.getElementById("dlg-form");
    const finish = result => { dlg.close(); form.onsubmit = null; resolve(result); };
    document.getElementById("dlg-cancel").onclick = () => finish(null);
    dlg.oncancel = () => finish(null);
    form.onsubmit = e => {
      e.preventDefault();
      const data = new FormData(form);
      const out = {};
      fields.forEach(f => {
        const raw = data.get(f.name);
        if (f.type === "number" || f.numeric) out[f.name] = raw === "" || raw === null ? null : Number(raw);
        else out[f.name] = raw;
      });
      finish(out);
    };
    dlg.showModal();
  });
}

// =====================================================================
// Sesion
// =====================================================================
function logout() {
  session = null;
  try { localStorage.removeItem("lab-session"); } catch (_) { /* sin almacenamiento */ }
  go("#/login");
  render();
}

function renderLogin() {
  view.innerHTML = `
    <div class="card login">
      <h2>Iniciar sesion</h2>
      <form id="login-form">
        <label>Usuario</label><input name="username" autocomplete="username" required>
        <label>Contrasena</label><input name="password" type="password" autocomplete="current-password" required>
        <p><button type="submit">Entrar</button></p>
      </form>
      <p class="muted">POST /api/auth/login &rarr; token JWT firmado con vencimiento.</p>
    </div>`;
  document.getElementById("login-form").onsubmit = async e => {
    e.preventDefault();
    const f = new FormData(e.target);
    const r = await api("/api/auth/login", { method: "POST", json: { username: f.get("username"), password: f.get("password") } });
    if (r.ok) {
      session = r.data;
      try { localStorage.setItem("lab-session", JSON.stringify(session)); } catch (_) { /* sin almacenamiento */ }
      toast(`Bienvenido ${session.username} (${session.role})`, "ok");
      go("#/" + (HOME[session.role] || "login"));
    }
  };
}

// =====================================================================
// Catalogos para formularios
// =====================================================================
async function loadPrograms() {
  const r = await api("/api/estudiantes/programas", { quiet: true });
  return r.ok ? r.data : [];
}
const programOptions = list => list.map(p => ({ value: p.idProgram, label: p.name }));
const subjectOptions = list => list.map(s => ({ value: s.id, label: `${s.code || s.id} · ${s.name}` }));
const docentOptions = list => list.map(d => ({ value: d.id, label: d.name }));

// =====================================================================
// ESTUDIANTES
// =====================================================================
const studentsState = { page: 0, name: "", code: "", programId: "", status: "", sortBy: "id", dir: "ASC" };

function studentFields(programs) {
  const year = new Date().getFullYear();
  return [
    { name: "code", label: "Codigo", required: true },
    { name: "email", label: "Correo", type: "email", required: true },
    { name: "name", label: "Nombre", required: true },
    { name: "lastName", label: "Apellido", required: true },
    { name: "birthYear", label: "Ano de nacimiento", type: "number", min: 1950, max: year, required: true },
    { name: "entryYear", label: "Ano de ingreso", type: "number", min: 1990, max: year, required: true },
    { name: "programId", label: "Programa", type: "select", numeric: true, options: programOptions(programs), required: true, wide: true }
  ];
}

async function renderStudents() {
  const s = studentsState;
  const q = new URLSearchParams({ pageNumber: s.page, pageSize: 10, sortBy: s.sortBy, sortDirection: s.dir });
  if (s.name) q.set("name", s.name);
  if (s.code) q.set("code", s.code);
  if (s.programId) q.set("programId", s.programId);
  if (s.status) q.set("status", s.status);
  view.innerHTML = `<div class="card"><h2>Estudiantes</h2><p class="muted">Cargando...</p></div>`;
  const [r, programs] = await Promise.all([api("/api/estudiantes?" + q), loadPrograms()]);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Estudiantes</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const page = r.data;

  view.innerHTML = `
    <div class="card">
      <h2>Estudiantes <span class="spacer"></span><button id="new-student">+ Nuevo estudiante</button></h2>
      <div class="toolbar">
        <div class="field"><label>Nombre</label><input id="f-name" value="${esc(s.name)}"></div>
        <div class="field"><label>Codigo</label><input id="f-code" value="${esc(s.code)}" size="10"></div>
        <div class="field"><label>Programa</label><select id="f-program"><option value="">Todos</option>
          ${programs.map(p => `<option value="${p.idProgram}" ${String(p.idProgram) === s.programId ? "selected" : ""}>${esc(p.name)}</option>`).join("")}</select></div>
        <div class="field"><label>Estado</label><select id="f-status">
          ${["", "ACTIVO", "INACTIVO"].map(v => `<option value="${v}" ${v === s.status ? "selected" : ""}>${v || "Todos"}</option>`).join("")}</select></div>
        <div class="field"><label>Ordenar por</label><select id="f-sort">
          ${[["id", "ID"], ["name", "Nombre"], ["lastName", "Apellido"], ["code", "Codigo"], ["birthYear", "Ano nac."]].map(([v, l]) =>
            `<option value="${v}" ${v === s.sortBy ? "selected" : ""}>${l}</option>`).join("")}</select></div>
        <div class="field"><label>Direccion</label><select id="f-dir">
          ${["ASC", "DESC"].map(v => `<option ${v === s.dir ? "selected" : ""}>${v}</option>`).join("")}</select></div>
        <button id="b-filter">Buscar</button>
      </div>
      ${table(["Foto", "ID", "Codigo", "Nombre", "Correo", "Programa", "Estado", ""], page.content.map(st => `
        <tr>
          <td>${photoTag(st.photoUrl)}</td><td>${st.id}</td><td>${esc(st.code)}</td>
          <td>${esc(st.name)} ${esc(st.lastName)}</td><td>${esc(st.email)}</td><td>${esc(st.programName)}</td>
          <td>${badge(st.status)}</td>
          <td class="actions">
            <button class="small" data-act="ver" data-id="${st.id}">Ver</button>
            <button class="small secondary" data-act="editar" data-id="${st.id}">Editar</button>
            <button class="small secondary" data-act="foto" data-id="${st.id}">Foto</button>
            ${st.status === "INACTIVO"
              ? `<button class="small ok" data-act="activar" data-id="${st.id}">Reactivar</button>`
              : `<button class="small danger" data-act="desactivar" data-id="${st.id}">Desactivar</button>`}
          </td>
        </tr>`))}
      ${pager(page, p => { s.page = p; renderStudents(); })}
      <p class="muted">"Desactivar" no borra al estudiante: queda INACTIVO, conserva su historial y no puede inscribirse (A1).</p>
    </div>`;

  document.getElementById("b-filter").onclick = () => {
    Object.assign(s, {
      name: document.getElementById("f-name").value.trim(), code: document.getElementById("f-code").value.trim(),
      programId: document.getElementById("f-program").value, status: document.getElementById("f-status").value,
      sortBy: document.getElementById("f-sort").value, dir: document.getElementById("f-dir").value, page: 0
    });
    renderStudents();
  };
  document.getElementById("new-student").onclick = async () => {
    const v = await formDialog({ title: "Nuevo estudiante", fields: studentFields(programs), submit: "Crear" });
    if (!v) return;
    const x = await api("/api/estudiantes", { method: "POST", json: v });
    if (x.ok) { toast(`Estudiante ${x.data.id} creado`, "ok"); go(`#/estudiante/${x.data.id}`); }
  };
  bindActions(view, {
    ver: id => go(`#/estudiante/${id}`),
    editar: id => editStudent(id, programs, renderStudents),
    foto: id => uploadPhoto(id, renderStudents),
    desactivar: id => setStudentState(id, false, renderStudents),
    activar: id => setStudentState(id, true, renderStudents)
  });
}

async function editStudent(id, programs, after) {
  const cur = await api(`/api/estudiantes/${id}`);
  if (!cur.ok) return;
  const v = await formDialog({ title: `Editar estudiante ${id}`, fields: studentFields(programs), values: cur.data,
    hint: "El codigo no cambia al editar (PUT reemplaza los demas campos)." });
  if (!v) return;
  const x = await api(`/api/estudiantes/${id}`, { method: "PUT", json: v });
  if (x.ok) { toast("Estudiante actualizado", "ok"); after(); }
}

async function setStudentState(id, activate, after) {
  if (!activate && !confirm(`Desactivar al estudiante ${id}? No se borra: conserva su historial pero no podra inscribirse.`)) return;
  const r = activate
    ? await api(`/api/estudiantes/${id}/activate`, { method: "POST" })
    : await api(`/api/estudiantes/${id}`, { method: "DELETE" });
  if (r.ok) { toast(`Estudiante ${id}: ${r.data.status}`, "ok"); after(); }
}

async function uploadPhoto(studentId, after) {
  const file = await pickFile("image/jpeg,image/png");
  if (!file) return;
  if (file.size > 2 * 1024 * 1024) { toast("La foto supera 2 MB"); return; }
  const body = new FormData();
  body.append("file", file);
  const r = await api(`/api/estudiantes/${studentId}/photo`, { method: "POST", body });
  if (r.ok) { toast("Fotografia guardada", "ok"); after(); }
}

// ---------- Ficha del estudiante: datos, foto, contacto, documentos, inscripciones ----------
async function renderStudentPage(id) {
  view.innerHTML = `<div class="card"><h2>Estudiante ${esc(id)}</h2><p class="muted">Cargando...</p></div>`;
  const [r, contact, docs, insc, programs] = await Promise.all([
    api(`/api/estudiantes/${id}`),
    api(`/api/estudiantes/${id}/contact`, { quiet: true }),
    api(`/api/estudiantes/${id}/documents`, { quiet: true }),
    api(`/api/inscripciones?studentId=${id}&pageSize=20&sortBy=id&sortDirection=DESC`, { quiet: true }),
    loadPrograms()
  ]);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Estudiante ${esc(id)}</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const s = r.data;
  const c = contact.ok ? contact.data : null;
  const reload = () => renderStudentPage(id);

  view.innerHTML = `
    <div class="card">
      <h2>${esc(s.name)} ${esc(s.lastName)} ${badge(s.status)}
        <span class="spacer"></span>
        <button class="secondary small" data-act="back">&laquo; Estudiantes</button>
        <button class="small" data-act="detalle">Ver /detalle</button>
        <button class="small secondary" data-act="editar">Editar</button>
        <button class="small secondary" data-act="foto">${s.photoUrl ? "Reemplazar foto" : "Subir foto"}</button>
        ${s.status === "INACTIVO" ? `<button class="small ok" data-act="activar">Reactivar</button>`
          : `<button class="small danger" data-act="desactivar">Desactivar</button>`}
      </h2>
      <div class="profile">${photoTag(s.photoUrl, true)}
        <dl class="kv">
          <dt>ID</dt><dd>${s.id}</dd><dt>Codigo</dt><dd>${esc(s.code)}</dd><dt>Correo</dt><dd>${esc(s.email)}</dd>
          <dt>Programa</dt><dd>${esc(s.programName)}</dd><dt>Ano de nacimiento</dt><dd>${s.birthYear}</dd>
          <dt>Ano de ingreso</dt><dd>${s.entryYear}</dd>
        </dl>
      </div>
    </div>
    <div class="cols">
      <div class="card">
        <h2>Contacto <span class="spacer"></span>
          ${c ? `<button class="small secondary" data-act="contacto-editar">Editar</button>
                 <button class="small danger" data-act="contacto-eliminar">Eliminar</button>`
              : `<button class="small" data-act="contacto-crear">+ Agregar</button>`}</h2>
        ${c ? `<dl class="kv"><dt>Direccion</dt><dd>${esc(c.address)}</dd><dt>Telefono</dt><dd>${esc(c.phoneOrCell)}</dd>
               <dt>Contacto de emergencia</dt><dd>${esc(c.emergencyContact)}</dd></dl>`
            : `<p class="empty">Sin contacto registrado (relacion 1:1).</p>`}
      </div>
      <div class="card">
        <h2>Documentos <span class="spacer"></span><button class="small" data-act="doc-crear">+ Agregar</button></h2>
        ${table(["ID", "Cedula", "EPS", "Certificados", ""], (docs.ok ? docs.data : []).map(d => `
          <tr><td>${d.id}</td><td>${esc(d.idCard)}</td><td>${esc(d.eps)}</td><td>${esc(d.certificates)}</td>
            <td class="actions"><button class="small secondary" data-act="doc-editar" data-id="${d.id}">Editar</button>
              <button class="small danger" data-act="doc-eliminar" data-id="${d.id}">Eliminar</button></td></tr>`), "Sin documentos (relacion 1:N).")}
      </div>
    </div>
    <div class="card">
      <h2>Inscripciones <span class="spacer"></span><button class="small" data-act="inscribir">+ Inscribir</button></h2>
      ${table(["ID", "Curso", "Periodo", "Estado", "Notas", ""], (insc.ok ? insc.data.content : []).map(i => `
        <tr><td>${i.id}</td><td>${i.cursoId}</td><td>${esc(i.period)}</td><td>${badge(i.status)}</td>
          <td>${(i.grades || []).map(g => `${esc(g.type)}: ${g.value}`).join(", ")}</td>
          <td class="actions"><button class="small" data-act="insc-ver" data-id="${i.id}">Ver</button></td></tr>`))}
    </div>`;

  const contactFields = [
    { name: "address", label: "Direccion", required: true, wide: true },
    { name: "phoneOrCell", label: "Telefono o celular", required: true },
    { name: "emergencyContact", label: "Contacto de emergencia", required: true }
  ];
  const docFields = [
    { name: "idCard", label: "Cedula", required: true },
    { name: "eps", label: "EPS" },
    { name: "certificates", label: "Certificados", type: "textarea", wide: true }
  ];
  bindActions(view, {
    back: () => go("#/estudiantes"),
    detalle: () => { detailId = id; go("#/detalle"); },
    editar: () => editStudent(id, programs, reload),
    foto: () => uploadPhoto(id, reload),
    desactivar: () => setStudentState(id, false, reload),
    activar: () => setStudentState(id, true, reload),
    "contacto-crear": async () => {
      const v = await formDialog({ title: "Agregar contacto", fields: contactFields, submit: "Crear" });
      if (v && (await api(`/api/estudiantes/${id}/contact`, { method: "POST", json: v })).ok) { toast("Contacto creado", "ok"); reload(); }
    },
    "contacto-editar": async () => {
      const v = await formDialog({ title: "Editar contacto", fields: contactFields, values: c });
      if (v && (await api(`/api/estudiantes/${id}/contact`, { method: "PUT", json: v })).ok) { toast("Contacto actualizado", "ok"); reload(); }
    },
    "contacto-eliminar": async () => {
      if (confirm("Eliminar el contacto?") && (await api(`/api/estudiantes/${id}/contact`, { method: "DELETE" })).ok) { toast("Contacto eliminado", "ok"); reload(); }
    },
    "doc-crear": async () => {
      const v = await formDialog({ title: "Agregar documento", fields: docFields, submit: "Crear" });
      if (v && (await api(`/api/estudiantes/${id}/documents`, { method: "POST", json: v })).ok) { toast("Documento agregado", "ok"); reload(); }
    },
    "doc-editar": async docId => {
      const d = docs.data.find(x => String(x.id) === docId);
      const v = await formDialog({ title: `Editar documento ${docId}`, fields: docFields, values: d });
      if (v && (await api(`/api/estudiantes/documentos/${docId}`, { method: "PUT", json: v })).ok) { toast("Documento actualizado", "ok"); reload(); }
    },
    "doc-eliminar": async docId => {
      if (confirm(`Eliminar el documento ${docId}?`) && (await api(`/api/estudiantes/documentos/${docId}`, { method: "DELETE" })).ok) { toast("Documento eliminado", "ok"); reload(); }
    },
    inscribir: () => { inscriptionPrefill = { studentId: id }; go("#/inscripciones"); },
    "insc-ver": inscId => go(`#/inscripcion/${inscId}`)
  });
}

// =====================================================================
// PROGRAMAS
// =====================================================================
async function renderPrograms() {
  view.innerHTML = `<div class="card"><h2>Programas</h2><p class="muted">Cargando...</p></div>`;
  const list = await api("/api/estudiantes/programas");
  if (!list.ok) { view.innerHTML = `<div class="card"><h2>Programas</h2><p>No se pudo cargar (${list.status}).</p></div>`; return; }
  const fields = [
    { name: "name", label: "Nombre", required: true, wide: true },
    { name: "faculty", label: "Facultad", wide: true },
    { name: "totalSemesters", label: "Semestres", type: "number", min: 1, max: 14, default: 10, required: true }
  ];
  view.innerHTML = `
    <div class="card">
      <h2>Programas academicos <span class="spacer"></span><button id="new-prog">+ Nuevo programa</button></h2>
      ${table(["ID", "Nombre", "Facultad", "Semestres", "Estudiantes", ""], list.data.map(p => `
        <tr><td>${p.idProgram}</td><td>${esc(p.name)}</td><td>${esc(p.faculty)}</td><td>${p.totalSemesters}</td><td>${p.studentCount}</td>
          <td class="actions"><button class="small secondary" data-act="editar" data-id="${p.idProgram}">Editar</button>
            <button class="small danger" data-act="eliminar" data-id="${p.idProgram}">Eliminar</button></td></tr>`))}
      <p class="muted">Un programa con estudiantes no se puede eliminar (409): el borrado en cascada eliminaria a sus estudiantes.</p>
    </div>`;
  document.getElementById("new-prog").onclick = async () => {
    const v = await formDialog({ title: "Nuevo programa", fields, submit: "Crear" });
    if (v && (await api("/api/estudiantes/programas", { method: "POST", json: v })).ok) { toast("Programa creado", "ok"); renderPrograms(); }
  };
  bindActions(view, {
    editar: async id => {
      const p = list.data.find(x => String(x.idProgram) === id);
      const v = await formDialog({ title: `Editar programa ${id}`, fields, values: p });
      if (v && (await api(`/api/estudiantes/programas/${id}`, { method: "PUT", json: v })).ok) { toast("Programa actualizado", "ok"); renderPrograms(); }
    },
    eliminar: async id => {
      if (confirm(`Eliminar el programa ${id}?`) && (await api(`/api/estudiantes/programas/${id}`, { method: "DELETE" })).ok) { toast("Programa eliminado", "ok"); renderPrograms(); }
    }
  });
}

// =====================================================================
// MATERIAS (catalogo cacheado) y PDFs
// =====================================================================
const subjectsState = { page: 0, name: "", semester: "", sortBy: "name", dir: "ASC" };

function subjectFields(programs) {
  return [
    { name: "code", label: "Codigo", required: true },
    { name: "name", label: "Nombre", required: true },
    { name: "credits", label: "Creditos", type: "number", min: 1, max: 10, default: 3, required: true },
    { name: "semester", label: "Semestre", type: "number", min: 1, max: 12, default: 1, required: true },
    { name: "program", label: "Programa", type: "select", numeric: true, options: programOptions(programs), default: 8, required: true, wide: true }
  ];
}

async function renderSubjects() {
  const s = subjectsState;
  const q = new URLSearchParams({ pageNumber: s.page, pageSize: 10, sortBy: s.sortBy, sortDirection: s.dir });
  if (s.name) q.set("name", s.name);
  if (s.semester) q.set("semester", s.semester);
  view.innerHTML = `<div class="card"><h2>Materias</h2><p class="muted">Cargando...</p></div>`;
  const [r, programs] = await Promise.all([api("/api/materias?" + q), isAdmin() ? loadPrograms() : Promise.resolve([])]);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Materias</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const page = r.data;
  view.innerHTML = `
    <div class="card">
      <h2>Catalogo de materias ${isAdmin() ? `<span class="spacer"></span><button id="new-subject">+ Nueva materia</button>` : ""}</h2>
      <div class="toolbar">
        <div class="field"><label>Nombre</label><input id="f-sname" value="${esc(s.name)}"></div>
        <div class="field"><label>Semestre</label><input id="f-sem" type="number" min="1" max="12" value="${esc(s.semester)}" style="width:80px"></div>
        <div class="field"><label>Ordenar por</label><select id="f-ssort">
          ${[["name", "Nombre"], ["credits", "Creditos"], ["semester", "Semestre"], ["id", "ID"]].map(([v, l]) =>
            `<option value="${v}" ${v === s.sortBy ? "selected" : ""}>${l}</option>`).join("")}</select></div>
        <div class="field"><label>Direccion</label><select id="f-sdir">
          ${["ASC", "DESC"].map(v => `<option ${v === s.dir ? "selected" : ""}>${v}</option>`).join("")}</select></div>
        <button id="b-sfilter">Buscar</button>
        <button class="secondary" id="b-reload">Consultar de nuevo</button>
        <span>${cacheBadge(r)}</span>
      </div>
      ${table(["ID", "Codigo", "Nombre", "Creditos", "Semestre", "Cursos", ""], page.content.map(m => `
        <tr><td>${m.id}</td><td>${esc(m.code)}</td><td>${esc(m.name)}</td><td>${m.credits}</td><td>${m.semester}</td><td>${m.courseCount}</td>
          <td class="actions">
            <button class="small secondary" data-act="pdfs" data-id="${m.id}">PDFs</button>
            ${isAdmin() ? `<button class="small secondary" data-act="editar" data-id="${m.id}">Editar</button>
                           <button class="small danger" data-act="eliminar" data-id="${m.id}">Eliminar</button>` : ""}
          </td></tr>
        <tr class="files" id="files-${m.id}" hidden><td colspan="7"></td></tr>`))}
      ${pager(page, p => { s.page = p; renderSubjects(); })}
      <p class="muted">El catalogo se sirve con cache (Redis). Cualquier cambio invalida el cache: la siguiente consulta es MISS.
        Una materia con cursos no se elimina (409): se desactivan sus cursos.</p>
    </div>`;
  document.getElementById("b-sfilter").onclick = () => {
    Object.assign(s, { name: document.getElementById("f-sname").value.trim(), semester: document.getElementById("f-sem").value,
      sortBy: document.getElementById("f-ssort").value, dir: document.getElementById("f-sdir").value, page: 0 });
    renderSubjects();
  };
  document.getElementById("b-reload").onclick = renderSubjects;
  const newBtn = document.getElementById("new-subject");
  if (newBtn) newBtn.onclick = async () => {
    const v = await formDialog({ title: "Nueva materia", fields: subjectFields(programs), submit: "Crear" });
    if (v && (await api("/api/materias", { method: "POST", json: v })).ok) { toast("Materia creada. Cache invalidado.", "ok"); renderSubjects(); }
  };
  bindActions(view, {
    pdfs: id => toggleFiles(id),
    editar: async id => {
      const m = page.content.find(x => String(x.id) === id);
      const v = await formDialog({ title: `Editar materia ${id}`, fields: subjectFields(programs), values: m });
      if (v && (await api(`/api/materias/${id}`, { method: "PUT", json: v })).ok) { toast("Materia actualizada. Cache invalidado.", "ok"); renderSubjects(); }
    },
    eliminar: async id => {
      if (confirm(`Eliminar la materia ${id} y sus PDFs?`) && (await api(`/api/materias/${id}`, { method: "DELETE" })).ok) { toast("Materia eliminada", "ok"); renderSubjects(); }
    }
  });
}

async function toggleFiles(subjectId) {
  const row = document.getElementById("files-" + subjectId);
  if (!row.hidden) { row.hidden = true; return; }
  row.hidden = false;
  const cell = row.firstElementChild;
  cell.innerHTML = `<span class="muted">Cargando PDFs...</span>`;
  const r = await api(`/api/materias/${subjectId}/files`);
  if (!r.ok) { cell.innerHTML = `No se pudieron cargar los PDFs (${r.status}).`; return; }
  cell.innerHTML = `
    <strong>Contenido tematico (PDF)</strong>
    ${r.data.length ? `<ul>${r.data.map(f => `
      <li><a href="${esc(f.downloadUrl)}" target="_blank" rel="noopener">${esc(f.originalName)}</a>
          <span class="muted">(${(f.sizeBytes / 1024).toFixed(0)} KB · URL valida ${f.urlExpiresInSeconds} s)</span>
          ${isAdmin() ? `<button class="small danger" data-delfile="${f.id}">Eliminar</button>` : ""}</li>`).join("")}</ul>`
      : `<p class="muted">Sin archivos.</p>`}
    ${isAdmin() ? `<button class="small" id="up-${subjectId}">Subir PDF (max 10 MB)</button>` : ""}`;
  const up = document.getElementById("up-" + subjectId);
  if (up) up.onclick = async () => {
    const file = await pickFile("application/pdf");
    if (!file) return;
    if (file.size > 10 * 1024 * 1024) { toast("El PDF supera 10 MB"); return; }
    const body = new FormData();
    body.append("file", file);
    if ((await api(`/api/materias/${subjectId}/files`, { method: "POST", body })).ok) { toast("PDF subido", "ok"); row.hidden = true; toggleFiles(subjectId); }
  };
  cell.querySelectorAll("[data-delfile]").forEach(b => b.onclick = async () => {
    if (confirm("Eliminar este PDF?") && (await api(`/api/materias/${subjectId}/files/${b.dataset.delfile}`, { method: "DELETE" })).ok) {
      row.hidden = true; toggleFiles(subjectId);
    }
  });
}

// =====================================================================
// DOCENTES
// =====================================================================
const docentsState = { page: 0, sortBy: "name", dir: "ASC" };
const docentFields = [
  { name: "name", label: "Nombre", required: true, wide: true },
  { name: "email", label: "Correo", type: "email" },
  { name: "typeContract", label: "Tipo de contrato", type: "select", options: ["PLANTA", "OCASIONAL", "TEMPORAL"].map(v => ({ value: v, label: v })), required: true },
  { name: "salary", label: "Salario", type: "number", min: 0, step: "1000" },
  { name: "academy", label: "Institucion de formacion" },
  { name: "certifications", label: "Certificaciones", type: "textarea", wide: true }
];

async function renderDocents() {
  const s = docentsState;
  view.innerHTML = `<div class="card"><h2>Docentes</h2><p class="muted">Cargando...</p></div>`;
  const r = await api(`/api/materias/docents?pageNumber=${s.page}&pageSize=10&sortBy=${s.sortBy}&sortDirection=${s.dir}`);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Docentes</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const page = r.data;
  view.innerHTML = `
    <div class="card">
      <h2>Docentes <span class="spacer"></span><button id="new-docent">+ Nuevo docente</button></h2>
      <div class="toolbar">
        <div class="field"><label>Ordenar por</label><select id="f-dsort">
          ${[["name", "Nombre"], ["id", "ID"], ["salary", "Salario"]].map(([v, l]) => `<option value="${v}" ${v === s.sortBy ? "selected" : ""}>${l}</option>`).join("")}</select></div>
        <div class="field"><label>Direccion</label><select id="f-ddir">${["ASC", "DESC"].map(v => `<option ${v === s.dir ? "selected" : ""}>${v}</option>`).join("")}</select></div>
        <button id="b-dfilter">Aplicar</button>
      </div>
      ${table(["ID", "Nombre", "Correo", "Contrato", "Salario", "Formacion", ""], page.content.map(d => `
        <tr><td>${d.id}</td><td>${esc(d.name)}</td><td>${esc(d.email)}</td><td>${esc(d.typeContract)}</td>
          <td>${d.salary != null ? Number(d.salary).toLocaleString("es-CO") : ""}</td><td>${esc(d.academy)}</td>
          <td class="actions"><button class="small secondary" data-act="editar" data-id="${d.id}">Editar</button>
            <button class="small danger" data-act="eliminar" data-id="${d.id}">Eliminar</button></td></tr>`))}
      ${pager(page, p => { s.page = p; renderDocents(); })}
      <p class="muted">Un docente con cursos no se puede eliminar (409): el borrado en cascada eliminaria sus cursos.</p>
    </div>`;
  document.getElementById("b-dfilter").onclick = () => {
    Object.assign(s, { sortBy: document.getElementById("f-dsort").value, dir: document.getElementById("f-ddir").value, page: 0 });
    renderDocents();
  };
  document.getElementById("new-docent").onclick = async () => {
    const v = await formDialog({ title: "Nuevo docente", fields: docentFields, submit: "Crear" });
    if (v && (await api("/api/materias/docents", { method: "POST", json: v })).ok) { toast("Docente creado", "ok"); renderDocents(); }
  };
  bindActions(view, {
    editar: async id => {
      const d = page.content.find(x => String(x.id) === id);
      const v = await formDialog({ title: `Editar docente ${id}`, fields: docentFields, values: d });
      if (v && (await api(`/api/materias/docents/${id}`, { method: "PUT", json: v })).ok) { toast("Docente actualizado", "ok"); renderDocents(); }
    },
    eliminar: async id => {
      if (confirm(`Eliminar el docente ${id}?`) && (await api(`/api/materias/docents/${id}`, { method: "DELETE" })).ok) { toast("Docente eliminado", "ok"); renderDocents(); }
    }
  });
}

// =====================================================================
// CURSOS (cupo y estado; no se cachean)
// =====================================================================
const coursesState = { page: 0, status: "", period: "" };

async function courseFields() {
  const [subjects, docents] = await Promise.all([fetchAll("/api/materias?sortBy=name"), fetchAll("/api/materias/docents?sortBy=name")]);
  return [
    { name: "name", label: "Nombre del curso", required: true, wide: true },
    { name: "subjectId", label: "Materia", type: "select", numeric: true, options: subjectOptions(subjects), required: true, wide: true },
    { name: "docentId", label: "Docente", type: "select", numeric: true, options: docentOptions(docents), required: true },
    { name: "period", label: "Periodo", default: "2026-2", required: true },
    { name: "schedule", label: "Horario", default: "Lunes 8:00-10:00" },
    { name: "capacity", label: "Cupo", type: "number", min: 1, default: 30, required: true, hint: "No puede ser menor que los cupos ya tomados" }
  ];
}

async function renderCourses() {
  const s = coursesState;
  const q = new URLSearchParams({ pageNumber: s.page, pageSize: 10, sortBy: "id", sortDirection: "DESC" });
  if (s.status) q.set("status", s.status);
  if (s.period) q.set("period", s.period);
  view.innerHTML = `<div class="card"><h2>Cursos</h2><p class="muted">Cargando...</p></div>`;
  const r = await api("/api/materias/courses?" + q);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Cursos</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const page = r.data;
  view.innerHTML = `
    <div class="card">
      <h2>Cursos <span class="spacer"></span><button id="new-course">+ Nuevo curso</button></h2>
      <div class="toolbar">
        <div class="field"><label>Estado</label><select id="f-cstatus">
          ${["", "ACTIVO", "INACTIVO"].map(v => `<option value="${v}" ${v === s.status ? "selected" : ""}>${v || "Todos"}</option>`).join("")}</select></div>
        <div class="field"><label>Periodo</label><input id="f-cperiod" value="${esc(s.period)}" placeholder="2026-2" size="8"></div>
        <button id="b-cfilter">Buscar</button>
      </div>
      ${table(["ID", "Curso", "Materia", "Docente", "Periodo", "Horario", "Cupos", "Estado", ""], page.content.map(c => `
        <tr><td>${c.id}</td><td>${esc(c.name)}</td><td>${esc(c.subjectName)}</td><td>${esc(c.docentName)}</td><td>${esc(c.period)}</td>
          <td>${esc(c.schedule)}</td><td>${c.enrolledCount} / ${c.capacity}</td><td>${badge(c.status)}</td>
          <td class="actions">
            <button class="small" data-act="inscritos" data-id="${c.id}">Inscritos</button>
            <button class="small secondary" data-act="editar" data-id="${c.id}">Editar</button>
            ${c.status === "INACTIVO" ? `<button class="small ok" data-act="activar" data-id="${c.id}">Reactivar</button>`
              : `<button class="small danger" data-act="desactivar" data-id="${c.id}">Desactivar</button>`}
          </td></tr>`))}
      ${pager(page, p => { s.page = p; renderCourses(); })}
      <p class="muted">Los cupos se toman con una sentencia atomica (A2) y nunca se cachean. "Desactivar" no borra el curso (A1):
        sus inscripciones se conservan y no acepta nuevas (422).</p>
    </div>`;
  document.getElementById("b-cfilter").onclick = () => {
    Object.assign(s, { status: document.getElementById("f-cstatus").value, period: document.getElementById("f-cperiod").value.trim(), page: 0 });
    renderCourses();
  };
  document.getElementById("new-course").onclick = async () => {
    const v = await formDialog({ title: "Nuevo curso", fields: await courseFields(), submit: "Crear",
      hint: "Con cupo 1 se demuestra el ultimo cupo: solo una inscripcion simultanea lo toma." });
    if (v && (await api("/api/materias/courses", { method: "POST", json: v })).ok) { toast("Curso creado", "ok"); s.page = 0; renderCourses(); }
  };
  bindActions(view, {
    inscritos: id => { Object.assign(inscriptionsState, { cursoId: id, studentId: "", status: "", page: 0 }); go("#/inscripciones"); },
    editar: async id => {
      const c = page.content.find(x => String(x.id) === id);
      const v = await formDialog({ title: `Editar curso ${id}`, fields: await courseFields(), values: c });
      if (v && (await api(`/api/materias/courses/${id}`, { method: "PUT", json: v })).ok) { toast("Curso actualizado", "ok"); renderCourses(); }
    },
    desactivar: async id => {
      if (!confirm(`Desactivar el curso ${id}? Sus inscripciones se conservan; no aceptara nuevas.`)) return;
      if ((await api(`/api/materias/courses/${id}`, { method: "DELETE" })).ok) { toast(`Curso ${id}: INACTIVO`, "ok"); renderCourses(); }
    },
    activar: async id => {
      if ((await api(`/api/materias/courses/${id}/activate`, { method: "POST" })).ok) { toast(`Curso ${id}: ACTIVO`, "ok"); renderCourses(); }
    }
  });
}

// =====================================================================
// INSCRIPCIONES (A2: cupo atomico, unica e idempotente)
// =====================================================================
const inscriptionsState = { page: 0, studentId: "", cursoId: "", status: "" };
let inscriptionPrefill = null;

async function renderInscriptions() {
  const s = inscriptionsState;
  const q = new URLSearchParams({ pageNumber: s.page, pageSize: 10, sortBy: "id", sortDirection: "DESC" });
  if (s.studentId) q.set("studentId", s.studentId);
  if (s.cursoId) q.set("cursoId", s.cursoId);
  if (s.status) q.set("status", s.status);
  view.innerHTML = `<div class="card"><h2>Inscripciones</h2><p class="muted">Cargando...</p></div>`;
  const [list, courses] = await Promise.all([api("/api/inscripciones?" + q), fetchAll("/api/materias/courses?status=ACTIVO&sortBy=id&sortDirection=DESC", 3)]);
  const pre = inscriptionPrefill || {};
  inscriptionPrefill = null;

  view.innerHTML = `
    <div class="card">
      <h2>Nueva inscripcion</h2>
      <form id="new-insc" class="toolbar">
        <div class="field"><label>Estudiante (id)</label><input name="studentId" type="number" min="1" value="${esc(pre.studentId || "")}" required style="width:110px"></div>
        <div class="field"><label>Curso (activos)</label><select name="cursoId">${courses.map(c =>
          `<option value="${c.id}">${c.id} · ${esc(c.name)} (${c.enrolledCount}/${c.capacity})</option>`).join("")}</select></div>
        <div class="field"><label>Periodo</label><input name="period" value="2026-2" size="8"></div>
        <button type="submit" id="btn-insc">Inscribir</button>
      </form>
      <div id="insc-result" class="muted">Cada intento envia una <code>Idempotency-Key</code> nueva y el boton se deshabilita mientras se envia:
        un doble clic o un reintento de red no crea dos inscripciones. Respuestas: 201 creada · 409 sin cupo o ya inscrito ·
        422 estudiante o curso inexistente o INACTIVO · 503 modulo caido.</div>
    </div>
    <div class="card">
      <h2>Inscripciones</h2>
      <div class="toolbar">
        <div class="field"><label>Estudiante</label><input id="f-istudent" type="number" min="1" value="${esc(s.studentId)}" style="width:110px"></div>
        <div class="field"><label>Curso</label><input id="f-icurso" type="number" min="1" value="${esc(s.cursoId)}" style="width:90px"></div>
        <div class="field"><label>Estado</label><select id="f-istatus">
          ${["", "activa", "completada", "cancelada"].map(v => `<option value="${v}" ${v === s.status ? "selected" : ""}>${v || "Todos"}</option>`).join("")}</select></div>
        <button id="b-ifilter">Buscar</button>
      </div>
      ${list.ok ? table(["ID", "Estudiante", "Curso", "Periodo", "Estado", "Notas", ""], list.data.content.map(i => `
        <tr><td>${i.id}</td><td>${i.studentId}</td><td>${i.cursoId}</td><td>${esc(i.period)}</td><td>${badge(i.status)}</td>
          <td>${(i.grades || []).map(g => `${esc(g.type)}: ${g.value}`).join(", ")}</td>
          <td class="actions"><button class="small" data-act="ver" data-id="${i.id}">Ver</button>
            <button class="small secondary" data-act="estado" data-id="${i.id}">Cambiar estado</button>
            ${i.status === "cancelada" ? "" : `<button class="small danger" data-act="cancelar" data-id="${i.id}">Cancelar</button>`}</td></tr>`))
        + pager(list.data, p => { s.page = p; renderInscriptions(); }) : `<p>No se pudo cargar (${list.status}).</p>`}
    </div>`;

  const form = document.getElementById("new-insc");
  form.onsubmit = async e => {
    e.preventDefault();
    const button = document.getElementById("btn-insc");
    if (button.disabled) return;
    button.disabled = true;                                   // evita el doble envio
    const key = crypto.randomUUID();                           // una clave por intento
    const f = new FormData(form);
    const r = await api("/api/inscripciones", { method: "POST", headers: { "Idempotency-Key": key }, quiet: true,
      json: { studentId: Number(f.get("studentId")), cursoId: Number(f.get("cursoId")), period: f.get("period") } });
    button.disabled = false;
    const replay = r.headers.get("Idempotent-Replayed") === "true";
    const box = document.getElementById("insc-result");
    box.className = "result " + (r.ok ? "ok" : "err");
    box.innerHTML = r.ok
      ? `<strong>${r.status}</strong> inscripcion ${r.data.id} ${replay ? "(repeticion: se devolvio la existente)" : "creada"} · clave <code>${esc(key)}</code>`
      : `<strong>${r.status}</strong> ${esc(errorText(r))} · clave <code>${esc(key)}</code>`;
    const trace = r.headers.get("x-trace-id");
    if (trace) box.innerHTML += ` · trace_id <a href="#/datalake" data-trace="${esc(trace)}"><code>${esc(trace)}</code></a>
      <span class="muted">(recorrido en el data lake tras el siguiente procesamiento)</span>`;
    const link = box.querySelector("[data-trace]");
    if (link) link.onclick = () => { dlState.trace = link.dataset.trace; };
    if (r.ok) setTimeout(renderInscriptions, 1500);
  };
  document.getElementById("b-ifilter").onclick = () => {
    Object.assign(s, { studentId: document.getElementById("f-istudent").value, cursoId: document.getElementById("f-icurso").value,
      status: document.getElementById("f-istatus").value, page: 0 });
    renderInscriptions();
  };
  bindActions(view, {
    ver: id => go(`#/inscripcion/${id}`),
    estado: id => changeInscriptionStatus(id, renderInscriptions),
    cancelar: id => cancelInscription(id, renderInscriptions)
  });
}

async function changeInscriptionStatus(id, after) {
  const v = await formDialog({ title: `Cambiar estado de la inscripcion ${id}`, submit: "Cambiar", fields: [
    { name: "newStatus", label: "Nuevo estado", type: "select", options: ["activa", "completada", "cancelada"].map(x => ({ value: x, label: x })), required: true },
    { name: "reason", label: "Motivo", wide: true }
  ], hint: "Cancelar libera el cupo; reactivar lo vuelve a tomar de forma atomica (409 si ya no hay)." });
  if (v && (await api(`/api/inscripciones/${id}/status`, { method: "PATCH", json: v })).ok) { toast("Estado actualizado", "ok"); after(); }
}

async function cancelInscription(id, after) {
  if (!confirm(`Cancelar la inscripcion ${id}? Conserva notas e historial y libera el cupo.`)) return;
  if ((await api(`/api/inscripciones/${id}`, { method: "DELETE" })).ok) { toast(`Inscripcion ${id} cancelada; cupo liberado`, "ok"); after(); }
}

// ---------- Ficha de la inscripcion: datos, notas e historial ----------
async function renderInscriptionPage(id) {
  view.innerHTML = `<div class="card"><h2>Inscripcion ${esc(id)}</h2><p class="muted">Cargando...</p></div>`;
  const [r, history] = await Promise.all([
    api(`/api/inscripciones/${id}`),
    api(`/api/inscripciones/${id}/status-history`, { quiet: true })
  ]);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Inscripcion ${esc(id)}</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const i = r.data;
  const reload = () => renderInscriptionPage(id);
  view.innerHTML = `
    <div class="card">
      <h2>Inscripcion ${i.id} ${badge(i.status)}
        <span class="spacer"></span>
        <button class="secondary small" data-act="back">&laquo; Inscripciones</button>
        <button class="small secondary" data-act="editar">Editar</button>
        <button class="small secondary" data-act="estado">Cambiar estado</button>
        ${i.status === "cancelada" ? "" : `<button class="small danger" data-act="cancelar">Cancelar</button>`}
      </h2>
      <dl class="kv">
        <dt>Estudiante</dt><dd><a href="#/estudiante/${i.studentId}">${i.studentId}</a> ${esc(i.studentName || "")}</dd>
        <dt>Curso</dt><dd>${i.cursoId} ${esc(i.courseName || "")}</dd>
        <dt>Periodo</dt><dd>${esc(i.period)}</dd>
        <dt>Fecha</dt><dd>${esc((i.inscriptionDate || "").replace("T", " ").slice(0, 16))}</dd>
      </dl>
    </div>
    <div class="cols">
      <div class="card">
        <h2>Notas <span class="spacer"></span><button class="small" data-act="nota">+ Agregar nota</button></h2>
        ${table(["Tipo", "Valor", ""], (i.grades || []).map(g => `
          <tr><td>${esc(g.type)}</td><td>${g.value}</td>
            <td class="actions"><button class="small danger" data-act="nota-eliminar" data-id="${g.id}">Eliminar</button></td></tr>`), "Sin notas.")}
      </div>
      <div class="card">
        <h2>Historial de estados</h2>
        ${table(["Fecha", "Anterior", "Nuevo", "Motivo"], (history.ok ? history.data : []).map(h => `
          <tr><td>${esc((h.changeDate || "").replace("T", " ").slice(0, 16))}</td><td>${badge(h.previousStatus)}</td>
            <td>${badge(h.newStatus)}</td><td>${esc(h.reason)}</td></tr>`), "Sin cambios registrados.")}
      </div>
    </div>`;
  bindActions(view, {
    back: () => go("#/inscripciones"),
    estado: () => changeInscriptionStatus(id, reload),
    cancelar: () => cancelInscription(id, reload),
    editar: async () => {
      const courses = await fetchAll("/api/materias/courses?sortBy=id&sortDirection=DESC", 3);
      const v = await formDialog({ title: `Editar inscripcion ${id}`, values: i, fields: [
        { name: "cursoId", label: "Curso", type: "select", numeric: true, wide: true, required: true,
          options: courses.map(c => ({ value: c.id, label: `${c.id} · ${c.name} (${c.enrolledCount}/${c.capacity}) ${c.status}` })) },
        { name: "period", label: "Periodo", required: true }
      ], hint: "Cambiar de curso libera el cupo del anterior y toma uno del nuevo (409 si no hay)." });
      if (!v) return;
      const x = await api(`/api/inscripciones/${id}`, { method: "PUT", json: { studentId: i.studentId, status: i.status, ...v } });
      if (x.ok) { toast("Inscripcion actualizada", "ok"); reload(); }
    },
    nota: async () => {
      const v = await formDialog({ title: "Agregar nota", submit: "Agregar", fields: [
        { name: "type", label: "Tipo", default: "Parcial 1", required: true },
        { name: "value", label: "Valor (0 a 5)", type: "number", min: 0, max: 5, step: "0.1", required: true }
      ] });
      if (v && (await api(`/api/inscripciones/${id}/grades`, { method: "POST", json: v })).ok) { toast("Nota agregada", "ok"); reload(); }
    },
    "nota-eliminar": async gradeId => {
      if (confirm("Eliminar esta nota?") && (await api(`/api/inscripciones/notas/${gradeId}`, { method: "DELETE" })).ok) { toast("Nota eliminada", "ok"); reload(); }
    }
  });
}

// =====================================================================
// DETALLE (endpoint de composicion del Gateway)
// =====================================================================
let detailId = null;

async function renderDetail() {
  const id = detailId || session.studentId || 1;
  view.innerHTML = `
    <div class="card">
      <h2>Detalle de estudiante <span class="muted">GET /api/estudiantes/{id}/detalle</span></h2>
      <div class="toolbar">
        <input id="d-id" type="number" min="1" value="${esc(id)}">
        <button id="b-detail">Consultar</button>
      </div>
      <div id="detail-body" class="muted">Cargando...</div>
    </div>`;
  document.getElementById("b-detail").onclick = () => { detailId = document.getElementById("d-id").value; renderDetail(); };
  const r = await api(`/api/estudiantes/${id}/detalle`);
  const body = document.getElementById("detail-body");
  if (!r.ok) { body.textContent = `Respuesta ${r.status}: ${errorText(r)}`; return; }
  const d = r.data;
  body.className = "";
  body.innerHTML = `
    <div class="profile">${photoTag(d.estudiante.fotoUrl, true)}
      <div><strong>${esc(d.estudiante.nombre)}</strong> (ID ${d.estudiante.id})<br>${esc(d.estudiante.programa)}</div>
    </div>
    <h3>Inscripciones (${d.inscripciones.length})</h3>
    ${table(["Periodo", "Curso", "Horario", "Docente", "Estado", "Notas"], d.inscripciones.map(i => `<tr>
        <td>${esc(i.periodo)}</td><td>${esc(i.curso && i.curso.nombre)}</td><td>${esc(i.curso && i.curso.horario)}</td>
        <td>${esc(i.curso && i.curso.docente && i.curso.docente.nombre)}</td><td>${badge(i.estado)}</td>
        <td>${(i.notas || []).map(n => esc(n.tipo) + ": " + esc(n.valor)).join(", ")}</td></tr>`), "Sin inscripciones.")}
    <details><summary class="muted">JSON completo</summary><pre>${esc(JSON.stringify(d, null, 2))}</pre></details>`;
}

// =====================================================================
// CACHE (estadisticas y prueba B3)
// =====================================================================
async function renderCache() {
  const r = await api("/api/cache/stats");
  const st = r.ok ? r.data : {};
  view.innerHTML = `
    <div class="card">
      <h2>Cache (Redis) ${badge(st.redis === "UP" ? "ACTIVO" : "INACTIVO")} <span class="muted">Redis: ${esc(st.redis)}</span></h2>
      <dl class="kv">
        <dt>TTL</dt><dd>${st.ttlSeconds} s</dd>
        <dt>Aciertos / fallos</dt><dd>${st.hits} / ${st.misses} · hit ratio ${st.hitRatio}%</dd>
        <dt>Invalidaciones</dt><dd>${st.invalidations}</dd>
        <dt>Invalidaciones perdidas (Redis caido)</dt><dd>${st.lostInvalidations}</dd>
        <dt>Recuperadas al volver Redis</dt><dd>${st.recoveredInvalidations}</dd>
        <dt>Pendientes</dt><dd>${esc((st.pendingInvalidations || []).join(", ") || "ninguna")}</dd>
        <dt>Caida simulada</dt><dd>${st.simulatedOutageSecondsLeft ? st.simulatedOutageSecondsLeft + " s restantes" : "no"}</dd>
        <dt>Ultimo error</dt><dd>${esc(st.lastRedisError || "")}</dd>
      </dl>
      <div class="toolbar" style="margin-top:14px">
        <button id="b-refresh">Actualizar</button>
        <button class="secondary" id="b-reset">Reiniciar contadores</button>
        <button class="danger" id="b-down">Simular Redis caido (60 s)</button>
        <button class="ok" id="b-up">Terminar caida simulada</button>
      </div>
      <p class="muted">Prueba B3: simule la caida, edite una materia (la invalidacion no se puede aplicar y queda pendiente),
        termine la caida y consulte Materias: la invalidacion pendiente se aplica antes de leer y no se sirve el dato viejo.</p>
    </div>`;
  document.getElementById("b-refresh").onclick = renderCache;
  document.getElementById("b-reset").onclick = async () => { await api("/api/cache/stats/reset", { method: "POST" }); renderCache(); };
  document.getElementById("b-down").onclick = async () => { await api("/api/cache/simulate-outage?seconds=60", { method: "POST" }); toast("Redis caido (simulado) por 60 s", "ok"); renderCache(); };
  document.getElementById("b-up").onclick = async () => { await api("/api/cache/simulate-outage?seconds=0", { method: "POST" }); toast("Caida simulada terminada", "ok"); renderCache(); };
}

// =====================================================================
// ESTUDIANTE: perfil (contacto y foto propios), inscribirse, mis notas
// =====================================================================
async function renderMyProfile() {
  if (!session.studentId) { view.innerHTML = `<div class="card">Este usuario no tiene estudiante asociado.</div>`; return; }
  const id = session.studentId;
  const [r, contact] = await Promise.all([api(`/api/estudiantes/${id}`), api(`/api/estudiantes/${id}/contact`, { quiet: true })]);
  if (!r.ok) { view.innerHTML = `<div class="card">No se pudo cargar su perfil (${r.status}).</div>`; return; }
  const s = r.data;
  const c = contact.ok ? contact.data : null;
  view.innerHTML = `
    <div class="card">
      <h2>Mi perfil ${badge(s.status)} <span class="spacer"></span>
        <button class="small secondary" data-act="foto">${s.photoUrl ? "Cambiar foto" : "Subir foto"}</button></h2>
      <div class="profile">${photoTag(s.photoUrl, true)}
        <dl class="kv"><dt>Nombre</dt><dd>${esc(s.name)} ${esc(s.lastName)}</dd><dt>Codigo</dt><dd>${esc(s.code)}</dd>
          <dt>Correo</dt><dd>${esc(s.email)}</dd><dt>Programa</dt><dd>${esc(s.programName)}</dd>
          <dt>Ano de ingreso</dt><dd>${s.entryYear}</dd></dl>
      </div>
      ${s.status === "INACTIVO" ? `<p class="result err">Su registro esta INACTIVO: no puede inscribirse a cursos nuevos. Comuniquese con registro academico.</p>` : ""}
    </div>
    <div class="card">
      <h2>Mis datos de contacto <span class="spacer"></span>
        <button class="small" data-act="contacto">${c ? "Actualizar" : "+ Registrar"}</button></h2>
      ${c ? `<dl class="kv"><dt>Direccion</dt><dd>${esc(c.address)}</dd><dt>Telefono</dt><dd>${esc(c.phoneOrCell)}</dd>
             <dt>Contacto de emergencia</dt><dd>${esc(c.emergencyContact)}</dd></dl>`
          : `<p class="empty">Aun no registra datos de contacto.</p>`}
    </div>`;
  const fields = [
    { name: "address", label: "Direccion", required: true, wide: true },
    { name: "phoneOrCell", label: "Telefono o celular", required: true },
    { name: "emergencyContact", label: "Contacto de emergencia", required: true }
  ];
  bindActions(view, {
    foto: () => uploadPhoto(id, renderMyProfile),
    contacto: async () => {
      const v = await formDialog({ title: "Mis datos de contacto", fields, values: c || {} });
      if (v && (await api(`/api/estudiantes/${id}/contact`, { method: c ? "PUT" : "POST", json: v })).ok) { toast("Contacto guardado", "ok"); renderMyProfile(); }
    }
  });
}

async function renderMyInscriptions() {
  view.innerHTML = `<div class="card"><h2>Mis inscripciones</h2><p class="muted">Cargando...</p></div>`;
  const [mine, courses] = await Promise.all([
    api("/api/mi/inscripciones"),
    fetchAll("/api/materias/courses?status=ACTIVO&sortBy=id&sortDirection=DESC", 5)
  ]);
  const list = mine.ok ? mine.data : [];
  const taken = new Set(list.filter(i => i.status !== "cancelada").map(i => i.cursoId));
  const active = list.filter(i => i.status !== "cancelada");
  const avgs = list.filter(i => i.promedio != null).map(i => i.promedio);
  view.innerHTML = `
    <div class="card">
      <h2>Mis inscripciones</h2>
      <div class="tiles">
        <div class="tile"><div class="v">${active.length}</div><div class="l">Cursos vigentes</div></div>
        <div class="tile"><div class="v">${list.filter(i => i.status === "completada").length}</div><div class="l">Completados</div></div>
        <div class="tile"><div class="v">${avgs.length ? (avgs.reduce((a, b) => a + b, 0) / avgs.length).toFixed(2) : "-"}</div><div class="l">Promedio general</div></div>
      </div>
      ${table(["Curso", "Materia", "Docente", "Horario", "Periodo", "Estado", "Notas", "Promedio", ""], list.map(i => `
        <tr><td>${esc(i.courseName || i.cursoId)}</td><td>${esc(i.materia)}</td><td>${esc(i.docente)}</td><td>${esc(i.horario)}</td>
          <td>${esc(i.period)}</td><td>${badge(i.status)}</td>
          <td>${(i.grades || []).map(g => `${esc(g.type)}: ${g.value}`).join(", ") || '<span class="muted">sin notas</span>'}</td>
          <td><strong>${i.promedio ?? ""}</strong></td>
          <td class="actions">${i.status === "activa" ? `<button class="small danger" data-act="cancelar" data-id="${i.id}">Cancelar</button>` : ""}</td></tr>`),
        "Aun no tiene inscripciones. Elija un curso abajo.")}
    </div>
    <div class="card">
      <h2>Cursos abiertos</h2>
      <div id="insc-result" class="muted">Cada intento envia una Idempotency-Key nueva y el boton se bloquea mientras se envia:
        un doble clic no crea dos inscripciones. Si no hay cupo, se informa (409) y no se toma nada.</div>
      ${table(["Curso", "Materia", "Docente", "Horario", "Periodo", "Cupos", ""], courses.map(c => `
        <tr><td>${esc(c.name)}</td><td>${esc(c.subjectName)}</td><td>${esc(c.docentName)}</td><td>${esc(c.schedule)}</td>
          <td>${esc(c.period)}</td><td>${c.availableSlots} de ${c.capacity}</td>
          <td class="actions">${taken.has(c.id) ? badge("inscrito")
            : `<button class="small" data-act="inscribir" data-id="${c.id}" ${c.availableSlots > 0 ? "" : "disabled"}>${c.availableSlots > 0 ? "Inscribirme" : "Sin cupo"}</button>`}</td></tr>`),
        "No hay cursos abiertos.")}
    </div>`;
  bindActions(view, {
    inscribir: async (cursoId, button) => {
      if (button.disabled) return;
      button.disabled = true;
      const key = crypto.randomUUID();
      const r = await api("/api/mi/inscripciones", { method: "POST", headers: { "Idempotency-Key": key }, json: { cursoId: Number(cursoId) }, quiet: true });
      const box = document.getElementById("insc-result");
      box.className = "result " + (r.ok ? "ok" : "err");
      box.textContent = r.ok ? `Inscripcion ${r.data.id} creada en ${r.data.courseName || "el curso " + cursoId}.` : `${r.status}: ${errorText(r)}`;
      if (r.ok) setTimeout(renderMyInscriptions, 1200); else button.disabled = false;
    },
    cancelar: async id => {
      if (!confirm("Cancelar esta inscripcion? Se libera su cupo; las notas e historial se conservan.")) return;
      if ((await api(`/api/mi/inscripciones/${id}`, { method: "DELETE" })).ok) { toast("Inscripcion cancelada", "ok"); renderMyInscriptions(); }
    }
  });
}

// =====================================================================
// DOCENTE: mis cursos, inscritos, notas y cierre
// =====================================================================
async function renderMyCourses() {
  view.innerHTML = `<div class="card"><h2>Mis cursos</h2><p class="muted">Cargando...</p></div>`;
  const r = await api("/api/docente/cursos");
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Mis cursos</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  const enrolled = r.data.reduce((a, c) => a + c.enrolledCount, 0);
  view.innerHTML = `
    <div class="card">
      <h2>Mis cursos</h2>
      <div class="tiles">
        <div class="tile"><div class="v">${r.data.filter(c => c.status !== "INACTIVO").length}</div><div class="l">Cursos activos</div></div>
        <div class="tile"><div class="v">${enrolled}</div><div class="l">Estudiantes inscritos</div></div>
      </div>
      ${table(["ID", "Curso", "Materia", "Periodo", "Horario", "Inscritos", "Estado", ""], r.data.map(c => `
        <tr><td>${c.id}</td><td>${esc(c.name)}</td><td>${esc(c.subjectName)}</td><td>${esc(c.period)}</td><td>${esc(c.schedule)}</td>
          <td>${c.enrolledCount} / ${c.capacity}</td><td>${badge(c.status)}</td>
          <td class="actions"><button class="small" data-act="ver" data-id="${c.id}">Inscritos y notas</button></td></tr>`),
        "No tiene cursos asignados. El administrador asigna los cursos en Cursos.")}
    </div>`;
  bindActions(view, { ver: id => go(`#/mi-curso/${id}`) });
}

async function renderMyCourse(cursoId) {
  view.innerHTML = `<div class="card"><h2>Curso ${esc(cursoId)}</h2><p class="muted">Cargando...</p></div>`;
  const r = await api(`/api/docente/cursos/${cursoId}/inscritos`);
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Curso ${esc(cursoId)}</h2><p>No se pudo cargar (${r.status}): ${esc(errorText(r))}</p></div>`; return; }
  const { curso, inscritos } = r.data;
  const reload = () => renderMyCourse(cursoId);
  const graded = inscritos.filter(i => i.promedio != null);
  view.innerHTML = `
    <div class="card">
      <h2>${esc(curso.name)} ${badge(curso.status)} <span class="spacer"></span>
        <button class="secondary small" data-act="back">&laquo; Mis cursos</button>
        <button class="small" data-act="nota-todos">+ Nota a todos</button></h2>
      <dl class="kv"><dt>Materia</dt><dd>${esc(curso.subjectName)}</dd><dt>Periodo</dt><dd>${esc(curso.period)}</dd>
        <dt>Horario</dt><dd>${esc(curso.schedule)}</dd><dt>Cupos</dt><dd>${curso.enrolledCount} / ${curso.capacity}</dd>
        <dt>Promedio del curso</dt><dd>${graded.length ? (graded.reduce((a, i) => a + i.promedio, 0) / graded.length).toFixed(2) : "-"}</dd></dl>
    </div>
    <div class="card">
      <h2>Inscritos (${inscritos.length})</h2>
      ${table(["Estudiante", "Estado", "Notas", "Promedio", ""], inscritos.map(i => `
        <tr><td>${esc(i.studentName || "Estudiante " + i.studentId)}<br><span class="muted">${esc(i.studentCode || "#" + i.studentId)} · ${esc(i.studentEmail || "")}</span></td><td>${badge(i.status)}</td>
          <td>${(i.grades || []).map(g => `<span class="chip">${esc(g.type)}: <strong>${g.value}</strong>
              ${i.status === "cancelada" ? "" : `<button title="Eliminar nota" data-act="borrar-nota" data-id="${i.id}:${g.id}">&times;</button>`}</span>`).join("") || '<span class="muted">sin notas</span>'}</td>
          <td><strong>${i.promedio ?? ""}</strong></td>
          <td class="actions">${i.status === "cancelada" ? '<span class="muted">cancelada por el estudiante</span>' : `
            <button class="small" data-act="nota" data-id="${i.id}">+ Nota</button>
            ${i.status === "activa" ? `<button class="small ok" data-act="cerrar" data-id="${i.id}">Marcar completada</button>`
              : `<button class="small secondary" data-act="reabrir" data-id="${i.id}">Reabrir</button>`}`}</td></tr>`),
        "Aun no hay estudiantes inscritos.")}
      <p class="muted">Escala 0.0 a 5.0. Solo puede calificar inscripciones de sus propios cursos: el Gateway lo verifica en cada peticion.</p>
    </div>`;
  const gradeFields = [
    { name: "type", label: "Tipo", default: "Parcial 1", required: true },
    { name: "value", label: "Valor (0.0 a 5.0)", type: "number", min: 0, max: 5, step: "0.1", required: true }
  ];
  const setStatus = async (id, newStatus) => {
    if ((await api(`/api/docente/inscripciones/${id}/estado`, { method: "PATCH", json: { newStatus, reason: newStatus === "completada" ? "Curso finalizado" : "Reabierta por el docente" } })).ok) {
      toast(`Inscripcion ${id}: ${newStatus}`, "ok"); reload();
    }
  };
  bindActions(view, {
    back: () => go("#/mis-cursos"),
    nota: async id => {
      const v = await formDialog({ title: "Registrar nota", submit: "Registrar", fields: gradeFields });
      if (v && (await api(`/api/docente/inscripciones/${id}/notas`, { method: "POST", json: v })).ok) { toast("Nota registrada", "ok"); reload(); }
    },
    "nota-todos": async () => {
      const open = inscritos.filter(i => i.status === "activa");
      if (!open.length) { toast("No hay inscripciones activas"); return; }
      const v = await formDialog({ title: `Nota para los ${open.length} inscritos activos`, submit: "Siguiente",
        fields: [{ name: "type", label: "Tipo de evaluacion", default: "Parcial 1", required: true, wide: true }] });
      if (!v) return;
      const fields = open.map(i => ({ name: "n" + i.id, label: i.studentName || "Estudiante " + i.studentId, type: "number", min: 0, max: 5, step: "0.1" }));
      const vals = await formDialog({ title: `${v.type}: notas`, submit: "Guardar", fields, hint: "Deje vacio para no registrar nota a ese estudiante." });
      if (!vals) return;
      let ok = 0;
      for (const i of open) {
        const value = vals["n" + i.id];
        if (value === null || value === undefined || Number.isNaN(value)) continue;
        if ((await api(`/api/docente/inscripciones/${i.id}/notas`, { method: "POST", json: { type: v.type, value } })).ok) ok++;
      }
      toast(`${ok} notas registradas`, "ok"); reload();
    },
    "borrar-nota": async pair => {
      const [id, gradeId] = pair.split(":");
      if (confirm("Eliminar esta nota?") && (await api(`/api/docente/inscripciones/${id}/notas/${gradeId}`, { method: "DELETE" })).ok) { toast("Nota eliminada", "ok"); reload(); }
    },
    cerrar: id => setStatus(id, "completada"),
    reabrir: id => setStatus(id, "activa")
  });
}

// =====================================================================
// MI CUENTA (todos los roles)
// =====================================================================
async function renderAccount() {
  const me = await api("/api/auth/me");
  const d = me.ok ? me.data : {};
  view.innerHTML = `
    <div class="card">
      <h2>Mi cuenta ${badge(session.role)}</h2>
      <dl class="kv"><dt>Usuario</dt><dd>${esc(d.username)}</dd><dt>Rol</dt><dd>${esc(d.role)}</dd>
        ${d.studentId ? `<dt>Estudiante</dt><dd>${d.studentId}</dd>` : ""}${d.docentId ? `<dt>Docente</dt><dd>${d.docentId}</dd>` : ""}
        <dt>La sesion vence</dt><dd>${esc(d.expiresAt ? new Date(d.expiresAt).toLocaleString("es-CO") : "")}</dd></dl>
      <p style="margin-top:14px"><button id="b-pass">Cambiar contrasena</button></p>
    </div>`;
  document.getElementById("b-pass").onclick = async () => {
    const v = await formDialog({ title: "Cambiar contrasena", submit: "Cambiar", fields: [
      { name: "currentPassword", label: "Contrasena actual", type: "password", required: true, wide: true },
      { name: "newPassword", label: "Nueva contrasena (min. 8)", type: "password", required: true },
      { name: "confirm", label: "Repita la nueva", type: "password", required: true }
    ] });
    if (!v) return;
    if (v.newPassword !== v.confirm) { toast("Las contrasenas nuevas no coinciden"); return; }
    if ((await api("/api/auth/me/password", { method: "PUT", json: { currentPassword: v.currentPassword, newPassword: v.newPassword } })).ok) toast("Contrasena actualizada", "ok");
  };
}

// =====================================================================
// USUARIOS (ADMIN): crear con rol, restablecer contrasena, eliminar
// =====================================================================
async function renderUsers() {
  view.innerHTML = `<div class="card"><h2>Usuarios</h2><p class="muted">Cargando...</p></div>`;
  const r = await api("/api/auth/users");
  if (!r.ok) { view.innerHTML = `<div class="card"><h2>Usuarios</h2><p>No se pudo cargar (${r.status}).</p></div>`; return; }
  view.innerHTML = `
    <div class="card">
      <h2>Usuarios <span class="spacer"></span><button id="new-user">+ Nuevo usuario</button></h2>
      ${table(["ID", "Usuario", "Rol", "Asociado a", "Creado", ""], r.data.map(u => `
        <tr><td>${u.id}</td><td>${esc(u.username)}</td><td>${badge(u.role)}</td>
          <td>${u.studentId ? `Estudiante <a href="#/estudiante/${u.studentId}">${u.studentId}</a>` : u.docentId ? `Docente ${u.docentId}` : ""}</td>
          <td>${esc((u.createdAt || "").replace("T", " ").slice(0, 16))}</td>
          <td class="actions"><button class="small secondary" data-act="clave" data-id="${u.id}">Restablecer contrasena</button>
            ${u.username === session.username ? "" : `<button class="small danger" data-act="eliminar" data-id="${u.id}">Eliminar</button>`}</td></tr>`))}
      <p class="muted">Tres roles: ADMIN administra todo; DOCENTE ve sus cursos y califica; ESTUDIANTE ve su perfil, se inscribe y consulta sus notas.
        Las contrasenas se guardan con BCrypt y nunca se devuelven. No se puede eliminar el ultimo ADMIN ni el propio usuario.</p>
    </div>`;
  document.getElementById("new-user").onclick = async () => {
    const docents = await fetchAll("/api/materias/docents?sortBy=name");
    const v = await formDialog({ title: "Nuevo usuario", submit: "Crear", fields: [
      { name: "username", label: "Usuario", required: true },
      { name: "password", label: "Contrasena (min. 8)", type: "password", required: true },
      { name: "role", label: "Rol", type: "select", options: ["ESTUDIANTE", "DOCENTE", "ADMIN"].map(x => ({ value: x, label: x })), required: true },
      { name: "studentId", label: "Id del estudiante (rol ESTUDIANTE)", type: "number", min: 1 },
      { name: "docentId", label: "Docente (rol DOCENTE)", type: "select", numeric: true, wide: true,
        options: [{ value: "", label: "-" }].concat(docentOptions(docents)) }
    ] });
    if (!v) return;
    if (v.role !== "ESTUDIANTE") v.studentId = null;
    if (v.role !== "DOCENTE") v.docentId = null;
    if ((await api("/api/auth/users", { method: "POST", json: v })).ok) { toast("Usuario creado", "ok"); renderUsers(); }
  };
  bindActions(view, {
    clave: async id => {
      const v = await formDialog({ title: `Restablecer contrasena del usuario ${id}`, submit: "Restablecer",
        fields: [{ name: "newPassword", label: "Nueva contrasena (min. 8)", type: "password", required: true, wide: true }] });
      if (v && (await api(`/api/auth/users/${id}/password`, { method: "PUT", json: v })).ok) toast("Contrasena restablecida", "ok");
    },
    eliminar: async id => {
      if (confirm(`Eliminar el usuario ${id}? Ya no podra iniciar sesion.`) && (await api(`/api/auth/users/${id}`, { method: "DELETE" })).ok) { toast("Usuario eliminado", "ok"); renderUsers(); }
    }
  });
}

// =====================================================================
// DATA LAKE (ADMIN): recolector, particiones year=/month=/day=/service=, consultas y trazas
// =====================================================================
const dlState = { prefix: "", query: null, trace: "" };
const fmt = n => Number(n || 0).toLocaleString("es-CO");
const kb = b => b >= 1048576 ? (b / 1048576).toFixed(1) + " MB" : (b / 1024).toFixed(1) + " KB";
const DL_QUERIES = {
  q1: "Rutas mas usadas", q2: "Errores por motivo", q3: "Embudo login → materias → inscripcion", q4: "Latencia por servicio",
  q5: "Trafico por dia", q6: "Trazabilidad entre modulos", q7: "Ultimo cupo (409 CupoAgotado)", q8: "Idempotencia", q9: "Privacidad (debe dar 0)"
};

function resultTable(res) {
  if (!res || !res.filas) return "";
  return table(res.columnas.map(esc), res.filas.map(r => `<tr>${r.map(v => `<td>${esc(Array.isArray(v) ? v.join(", ") : v)}</td>`).join("")}</tr>`), "Sin filas (aun no hay datos para esta consulta).");
}

async function renderDataLake() {
  view.innerHTML = `<div class="card"><h2>Data lake</h2><p class="muted">Cargando...</p></div>`;
  const st = await api("/api/datalake/estado", { quiet: true });
  const s = st.ok ? st.data : null;
  const L = s ? s.lago : {};
  const when = x => x && x.cuando ? new Date(x.cuando).toLocaleTimeString("es-CO") : "-";
  view.innerHTML = `
    <div class="card">
      <h2>Data lake ${badge(s ? "ACTIVO" : "INACTIVO")} <span class="muted">${s ? "bucket " + esc(s.bucket || "(solo local)") : "el recolector no responde (" + st.status + ")"}</span>
        <span class="spacer"></span><button class="small secondary" id="b-dl-refresh">Actualizar</button>
        <button class="small" id="b-dl-proc">Procesar ahora</button>
        <button class="small secondary" id="b-dl-comp">Compactar dias cerrados</button></h2>
      ${s ? `
      <div class="tiles">
        <div class="tile"><div class="v">${fmt(s.lineas_recibidas)}</div><div class="l">Lineas recibidas de los modulos (desde ${esc(new Date(s.inicio).toLocaleString("es-CO"))})</div></div>
        <div class="tile"><div class="v">${fmt(L.filas)}</div><div class="l">Filas en Parquet</div></div>
        <div class="tile"><div class="v">${fmt(L.archivos)}</div><div class="l">Archivos · ${kb(L.bytes)} · medio ${kb(L.tamano_medio_bytes)}</div></div>
        <div class="tile"><div class="v">${fmt(L.raw_pendientes)}</div><div class="l">Lotes RAW por procesar (nunca se suben)</div></div>
        <div class="tile"><div class="v">${fmt((s.pendientes_subir || []).length)}</div><div class="l">Particiones por subir</div></div>
      </div>
      <p class="muted">Organizacion: <code>${esc(s.configuracion.organizacion)}</code> · recoleccion cada ${s.configuracion.intervalo_recoleccion_s} s (ultima ${when(s.ultima_recoleccion)}),
        subida cada ${s.configuracion.intervalo_subida_s} s (ultima ${when(s.ultima_subida)}), compactacion diaria (ultima ${when(s.ultima_compactacion)}).
        Politica de cuerpos: <code>${esc(s.configuracion.politica)}</code>.
        ${s.ultimo_error ? `<br><span style="color:var(--danger)">Ultimo error: ${esc(s.ultimo_error)}</span>` : ""}</p>
      ${table(["Servicio", "Archivos", "Filas", "Tamano"], Object.entries(L.por_servicio || {}).map(([k, v]) =>
        `<tr><td>${esc(k)}</td><td>${fmt(v.archivos)}</td><td>${fmt(v.filas)}</td><td>${kb(v.bytes)}</td></tr>`), "Aun no hay Parquet: haga algunas peticiones y pulse Procesar ahora.")}` : ""}
    </div>
    <div class="card"><h2>Particiones</h2><div id="dl-parts" class="muted">Cargando...</div></div>
    <div class="card"><h2>Consultas</h2>
      <div class="toolbar">${Object.entries(DL_QUERIES).map(([k, l]) => `<button class="small ${dlState.query === k ? "" : "secondary"}" data-q="${k}">${k} · ${esc(l)}</button>`).join("")}</div>
      <div id="dl-query" class="muted">Elija una consulta. Se ejecuta con DuckDB sobre los Parquet del lago (horas en UTC).</div>
    </div>
    <div class="card"><h2>Recorrido de una peticion (trace_id)</h2>
      <div class="toolbar"><div class="field"><label>trace_id</label><input id="dl-trace" size="22" value="${esc(dlState.trace)}" placeholder="p. ej. 9b70e754e300721a"></div>
        <button id="b-trace">Ver recorrido</button><button class="secondary" id="b-trace-auto">La ultima que paso por mas modulos</button></div>
      <div id="dl-trace-out"></div>
    </div>`;
  document.getElementById("b-dl-refresh").onclick = renderDataLake;
  document.getElementById("b-dl-proc").onclick = async () => {
    const r = await api("/api/datalake/procesar", { method: "POST" });
    if (r.ok) { toast(`Procesadas ${fmt(r.data.recoleccion.validas)} lineas; ${r.data.subida ? fmt(r.data.subida.subidos) + " archivos subidos" : "sin bucket"}`, "ok"); renderDataLake(); }
  };
  document.getElementById("b-dl-comp").onclick = async () => {
    const r = await api("/api/datalake/compactar", { method: "POST" });
    if (r.ok) { toast(`Compactacion: ${r.data.archivos_antes} archivos → ${r.data.archivos_despues}`, "ok"); renderDataLake(); }
  };
  view.querySelectorAll("[data-q]").forEach(b => b.onclick = () => { dlState.query = b.dataset.q; runDlQuery(); view.querySelectorAll("[data-q]").forEach(x => x.classList.toggle("secondary", x !== b)); });
  document.getElementById("b-trace").onclick = () => { dlState.trace = document.getElementById("dl-trace").value.trim(); showTrace(dlState.trace); };
  document.getElementById("b-trace-auto").onclick = () => showTrace("auto");
  renderPartitions();
  if (dlState.query) runDlQuery();
  if (dlState.trace) showTrace(dlState.trace);
}

async function renderPartitions() {
  const box = document.getElementById("dl-parts");
  const r = await api("/api/datalake/particiones?" + new URLSearchParams({ prefijo: dlState.prefix }), { quiet: true });
  if (!r.ok) { box.textContent = `No se pudo listar (${r.status}).`; return; }
  const parts = dlState.prefix ? dlState.prefix.split("/") : [];
  box.className = "";
  box.innerHTML = `
    <div class="crumbs"><a data-crumb="">lake</a>${parts.map((x, i) => ` / <a data-crumb="${esc(parts.slice(0, i + 1).join("/"))}">${esc(x)}</a>`).join("")}</div>
    ${r.data.carpetas.length ? `<div class="folders">${r.data.carpetas.map(f =>
      `<button class="folder" data-folder="${esc(f.nombre)}">&#128193; ${esc(f.nombre)} <span class="muted">${f.archivos} arch. · ${kb(f.bytes)}</span></button>`).join("")}</div>` : ""}
    ${r.data.archivos.length ? table(["Archivo Parquet", "Tamano", "Escrito"], r.data.archivos.map(f =>
      `<tr><td><code>${esc(f.nombre)}</code></td><td>${kb(f.bytes)}</td><td>${esc(new Date(f.modificado).toLocaleString("es-CO"))}</td></tr>`)) : ""}
    ${!r.data.carpetas.length && !r.data.archivos.length ? `<p class="empty">Vacio.</p>` : ""}
    <p class="muted">Espejo local del bucket: las mismas carpetas que se ven en IBM Cloud Object Storage. Las horas de las particiones son UTC (Colombia es UTC-5).</p>`;
  box.querySelectorAll("[data-crumb]").forEach(a => a.onclick = () => { dlState.prefix = a.dataset.crumb; renderPartitions(); });
  box.querySelectorAll("[data-folder]").forEach(b => b.onclick = () => { dlState.prefix = (dlState.prefix ? dlState.prefix + "/" : "") + b.dataset.folder; renderPartitions(); });
}

async function runDlQuery() {
  const box = document.getElementById("dl-query");
  box.innerHTML = `<p class="muted">Consultando...</p>`;
  const r = await api(`/api/datalake/consulta/${dlState.query}`);
  if (!r.ok) { box.textContent = `Error ${r.status}: ${errorText(r)}`; return; }
  box.className = "";
  const privacy = dlState.query === "q9" && r.data.filas[0];
  box.innerHTML = `<h3>${esc(r.data.consulta)} · ${esc(r.data.titulo)}</h3>${resultTable(r.data)}
    ${privacy ? `<p class="result ${privacy[1] === 0 && privacy[2] === 0 ? "ok" : "err"}">${privacy[1] === 0 && privacy[2] === 0
      ? "Correcto: ningun cuerpo guardado tiene contrasena, correo, token o telefono, y todos los usuarios estan como hash."
      : "Atencion: hay datos sensibles en el lago. Revise redaction_policy.json."}</p>` : ""}`;
}

async function showTrace(id) {
  const box = document.getElementById("dl-trace-out");
  if (!id) return;
  box.innerHTML = `<p class="muted">Buscando...</p>`;
  const r = await api(`/api/datalake/traza/${encodeURIComponent(id)}`);
  if (!r.ok) { box.textContent = `Error ${r.status}: ${errorText(r)}`; return; }
  const d = r.data;
  if (!d.filas.length) { box.innerHTML = `<p class="empty">No hay lineas con ese trace_id (si es muy reciente, pulse Procesar ahora).</p>`; return; }
  dlState.trace = d.trace_id;
  document.getElementById("dl-trace").value = d.trace_id;
  const ci = Object.fromEntries(d.columnas.map((c, i) => [c, i]));
  const toMs = s => { const [h, m, x] = s.split(":"); return (+h * 3600 + +m * 60 + parseFloat(x)) * 1000; };
  const t0 = Math.min(...d.filas.map(f => toMs(f[ci.inicio])));
  const span = Math.max(1, Math.max(...d.filas.map(f => toMs(f[ci.fin]))) - t0);
  box.innerHTML = `
    <p class="muted">trace_id <code>${esc(d.trace_id)}</code>: ${d.filas.length} lineas en ${new Set(d.filas.map(f => f[ci.servicio])).size} servicios, ${Math.round(span)} ms en total.</p>
    ${table(["Servicio", "Metodo y ruta", "Codigo", "ms", "Linea de tiempo", "Motivo", "Cuerpo guardado"], d.filas.map(f => {
      const left = ((toMs(f[ci.inicio]) - t0) / span) * 100, width = Math.max(0.8, (f[ci.latency_ms] / span) * 100);
      return `<tr><td>${esc(f[ci.servicio])}</td><td><code>${esc(f[ci.metodo])} ${esc(f[ci.ruta])}</code></td>
        <td><span class="badge s${String(f[ci.codigo])[0]}">${f[ci.codigo]}</span></td><td>${f[ci.latency_ms]}</td>
        <td style="min-width:180px"><div class="tl"><span style="left:${left}%;width:${Math.min(width, 100 - left)}%" title="${esc(f[ci.inicio])} → ${esc(f[ci.fin])}"></span></div></td>
        <td>${esc(f[ci.motivo])}</td><td><code>${esc(f[ci.cuerpo] || "")}</code></td></tr>`;
    }))}`;
}

// =====================================================================
// Navegacion por rol
// =====================================================================
const MENUS = {
  ADMIN: [["estudiantes", "Estudiantes"], ["programas", "Programas"], ["materias", "Materias"], ["docentes", "Docentes"],
    ["cursos", "Cursos"], ["inscripciones", "Inscripciones"], ["detalle", "Detalle"], ["usuarios", "Usuarios"],
    ["cache", "Cache"], ["datalake", "Data lake"], ["mi-cuenta", "Mi cuenta"]],
  DOCENTE: [["mis-cursos", "Mis cursos"], ["materias", "Catalogo"], ["mi-cuenta", "Mi cuenta"]],
  ESTUDIANTE: [["mi-perfil", "Mi perfil"], ["mis-inscripciones", "Inscripciones y notas"], ["materias", "Catalogo"],
    ["detalle", "Detalle"], ["mi-cuenta", "Mi cuenta"]]
};
const HOME = { ADMIN: "estudiantes", DOCENTE: "mis-cursos", ESTUDIANTE: "mi-perfil" };
// Rutas internas (no en el menu) permitidas a cada rol, ademas de las del menu
const EXTRA_ROUTES = { ADMIN: ["estudiante", "inscripcion"], DOCENTE: ["mi-curso"], ESTUDIANTE: [] };

const ROUTES = {
  "estudiantes": renderStudents, "estudiante": renderStudentPage, "programas": renderPrograms, "materias": renderSubjects,
  "docentes": renderDocents, "cursos": renderCourses, "inscripciones": renderInscriptions, "inscripcion": renderInscriptionPage,
  "detalle": renderDetail, "usuarios": renderUsers, "cache": renderCache, "datalake": renderDataLake,
  "mi-perfil": renderMyProfile, "mis-inscripciones": renderMyInscriptions,
  "mis-cursos": renderMyCourses, "mi-curso": renderMyCourse, "mi-cuenta": renderAccount
};

function render() {
  const nav = document.getElementById("nav");
  const sessionBox = document.getElementById("session");
  if (!session || !MENUS[session.role]) {
    nav.hidden = true;
    sessionBox.hidden = true;
    renderLogin();
    return;
  }
  nav.hidden = false;
  sessionBox.hidden = false;
  document.getElementById("who").textContent = `${session.username} · ${session.role}`;

  const role = session.role;
  const [route, param] = (location.hash.replace("#/", "") || HOME[role]).split("/");
  const menu = MENUS[role];
  const active = { estudiante: "estudiantes", inscripcion: "inscripciones", "mi-curso": "mis-cursos" }[route] || route;
  nav.innerHTML = menu.map(([r, l]) => `<a href="#/${r}" class="${r === active ? "active" : ""}">${l}</a>`).join("");

  const allowed = menu.map(m => m[0]).concat(EXTRA_ROUTES[role]);
  if (!allowed.includes(route)) { go("#/" + HOME[role]); return; }
  ROUTES[route](param);
}

render();
