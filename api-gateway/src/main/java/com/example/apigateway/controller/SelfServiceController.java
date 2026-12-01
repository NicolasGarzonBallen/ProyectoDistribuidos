package com.example.apigateway.controller;

import com.example.apigateway.client.GatewayUnavailableException;
import com.example.apigateway.client.RetryableGatewayClient;
import com.example.apigateway.config.ServiceUrlsConfig;
import com.example.apigateway.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Autoservicio por rol (patron BFF). El Gateway toma la identidad del TOKEN, nunca del cuerpo:
 *
 *  ESTUDIANTE  /api/mi/**
 *   - GET    /api/mi/inscripciones        sus inscripciones con curso, docente, horario, notas y promedio
 *   - POST   /api/mi/inscripciones        se inscribe a un curso (mismas garantias A2: cupo atomico,
 *                                         unicidad e Idempotency-Key)
 *   - DELETE /api/mi/inscripciones/{id}   cancela SU inscripcion (libera el cupo)
 *
 *  DOCENTE     /api/docente/**
 *   - GET    /api/docente/cursos                         sus cursos con cupos
 *   - GET    /api/docente/cursos/{id}/inscritos          inscritos de SU curso con notas y promedio
 *   - POST   /api/docente/inscripciones/{id}/notas       registra una nota (0.0 a 5.0)
 *   - DELETE /api/docente/inscripciones/{id}/notas/{n}   elimina una nota
 *   - PATCH  /api/docente/inscripciones/{id}/estado      cierra (completada) o reabre (activa)
 *
 * Si el recurso no es del usuario se responde 404 (no se revela que existe).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Autoservicio", description = "Endpoints del Gateway para ESTUDIANTE (/api/mi) y DOCENTE (/api/docente)")
public class SelfServiceController {

    private static final Set<String> DOCENT_STATUSES = Set.of("activa", "completada");

    private final RetryableGatewayClient client;
    private final ServiceUrlsConfig urls;
    private final ObjectMapper mapper;

    // ================================================================ ESTUDIANTE

    @GetMapping("/api/mi/inscripciones")
    @Operation(summary = "ESTUDIANTE: sus inscripciones con curso, docente, horario, notas y promedio")
    public ResponseEntity<?> myInscriptions(HttpServletRequest req) {
        AuthenticatedUser u = user(req);
        if (u.studentId() == null) return error(403, "El usuario no tiene estudiante asociado");
        return guarded(() -> {
            ArrayNode list = fetchAllPages(req, "inscription-service",
                urls.getInscriptionServiceUrl() + "/api/inscriptions?studentId=" + u.studentId() + "&sortBy=id&sortDirection=DESC");
            Map<Long, JsonNode> courses = new HashMap<>();
            for (JsonNode i : list) {
                long cid = i.path("cursoId").asLong();
                JsonNode c = courses.computeIfAbsent(cid, id -> getJson(req, "subject-service", urls.getSubjectServiceUrl() + "/api/courses/" + id));
                ObjectNode o = (ObjectNode) i;
                if (c != null) {
                    if (o.path("courseName").isNull() || o.path("courseName").isMissingNode()) o.put("courseName", c.path("name").asText(""));
                    o.put("materia", c.path("subjectName").asText(""));
                    o.put("docente", c.path("docentName").asText(""));
                    o.put("horario", c.path("schedule").asText(""));
                }
                o.put("promedio", average(i.path("grades")));
            }
            return ResponseEntity.ok(list);
        });
    }

    @PostMapping("/api/mi/inscripciones")
    @Operation(summary = "ESTUDIANTE: inscribirse a un curso. Body {cursoId}. Header Idempotency-Key recomendado")
    public ResponseEntity<?> enroll(HttpServletRequest req, @RequestBody Map<String, Object> body,
                                    @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        AuthenticatedUser u = user(req);
        if (u.studentId() == null) return error(403, "El usuario no tiene estudiante asociado");
        Object cursoId = body.get("cursoId");
        if (!(cursoId instanceof Number)) return error(400, "cursoId es obligatorio");
        return guarded(() -> {
            JsonNode course = getJson(req, "subject-service", urls.getSubjectServiceUrl() + "/api/courses/" + cursoId);
            if (course == null) return error(422, "El curso " + cursoId + " no existe");
            Map<String, Object> payload = Map.of("studentId", u.studentId(), "cursoId", cursoId,
                "period", course.path("period").asText(""));
            HttpHeaders h = headers(req);
            // La clave se aisla por estudiante: nadie puede "repetir" la clave de otro y ver su inscripcion.
            if (key != null && !key.isBlank()) h.set("Idempotency-Key", "st" + u.studentId() + ":" + key.trim());
            return client.forward("inscription-service", urls.getInscriptionServiceUrl() + "/api/inscriptions",
                HttpMethod.POST, h, json(payload));
        });
    }

    @DeleteMapping("/api/mi/inscripciones/{id}")
    @Operation(summary = "ESTUDIANTE: cancelar SU inscripcion (conserva notas e historial y libera el cupo)")
    public ResponseEntity<?> cancelMine(HttpServletRequest req, @PathVariable long id) {
        AuthenticatedUser u = user(req);
        return guarded(() -> {
            JsonNode i = getJson(req, "inscription-service", urls.getInscriptionServiceUrl() + "/api/inscriptions/" + id);
            if (i == null || u.studentId() == null || i.path("studentId").asLong() != u.studentId()) {
                return error(404, "No tiene una inscripcion con id " + id);
            }
            return client.forward("inscription-service", urls.getInscriptionServiceUrl() + "/api/inscriptions/" + id,
                HttpMethod.DELETE, headers(req), null);
        });
    }

    // ================================================================ DOCENTE

    @GetMapping("/api/docente/cursos")
    @Operation(summary = "DOCENTE: sus cursos con cupos")
    public ResponseEntity<?> myCourses(HttpServletRequest req) {
        AuthenticatedUser u = user(req);
        return guarded(() -> ResponseEntity.ok(fetchAllPages(req, "subject-service",
            urls.getSubjectServiceUrl() + "/api/courses?docentId=" + u.docentId() + "&sortBy=id&sortDirection=DESC")));
    }

    @GetMapping("/api/docente/cursos/{cursoId}/inscritos")
    @Operation(summary = "DOCENTE: inscritos de SU curso, con notas y promedio")
    public ResponseEntity<?> enrolled(HttpServletRequest req, @PathVariable long cursoId) {
        AuthenticatedUser u = user(req);
        return guarded(() -> {
            JsonNode course = ownCourse(req, u, cursoId);
            if (course == null) return error(404, "No tiene un curso con id " + cursoId);
            ArrayNode list = fetchAllPages(req, "inscription-service",
                urls.getInscriptionServiceUrl() + "/api/inscriptions?cursoId=" + cursoId + "&sortBy=id&sortDirection=ASC");
            for (JsonNode i : list) {
                ObjectNode o = (ObjectNode) i;
                o.put("promedio", average(i.path("grades")));
                // El listado del modulo no trae el nombre: el docente necesita saber a quien califica
                JsonNode st = getJson(req, "student-service", urls.getStudentServiceUrl() + "/api/students/" + i.path("studentId").asLong());
                if (st != null) {
                    o.put("studentName", st.path("name").asText("") + " " + st.path("lastName").asText(""));
                    o.put("studentCode", st.path("code").asText(""));
                    o.put("studentEmail", st.path("email").asText(""));
                }
            }
            ObjectNode out = mapper.createObjectNode();
            out.set("curso", course);
            out.set("inscritos", list);
            return ResponseEntity.ok(out);
        });
    }

    @PostMapping("/api/docente/inscripciones/{id}/notas")
    @Operation(summary = "DOCENTE: registrar una nota (0.0 a 5.0) en una inscripcion de SU curso")
    public ResponseEntity<?> addGrade(HttpServletRequest req, @PathVariable long id, @RequestBody Map<String, Object> body) {
        AuthenticatedUser u = user(req);
        return guarded(() -> {
            if (ownInscription(req, u, id) == null) return error(404, "No tiene una inscripcion con id " + id);
            return client.forward("inscription-service", urls.getInscriptionServiceUrl() + "/api/inscriptions/" + id + "/grades",
                HttpMethod.POST, headers(req), json(Map.of("type", String.valueOf(body.getOrDefault("type", "")),
                    "value", body.get("value") == null ? "" : body.get("value"))));
        });
    }

    @DeleteMapping("/api/docente/inscripciones/{id}/notas/{gradeId}")
    @Operation(summary = "DOCENTE: eliminar una nota de una inscripcion de SU curso")
    public ResponseEntity<?> deleteGrade(HttpServletRequest req, @PathVariable long id, @PathVariable long gradeId) {
        AuthenticatedUser u = user(req);
        return guarded(() -> {
            JsonNode i = ownInscription(req, u, id);
            boolean hasGrade = i != null && i.path("grades").findValues("id").stream().anyMatch(g -> g.asLong() == gradeId);
            if (!hasGrade) return error(404, "No existe la nota " + gradeId + " en la inscripcion " + id);
            return client.forward("inscription-service", urls.getInscriptionServiceUrl() + "/api/grades/" + gradeId,
                HttpMethod.DELETE, headers(req), null);
        });
    }

    @PatchMapping("/api/docente/inscripciones/{id}/estado")
    @Operation(summary = "DOCENTE: cerrar (completada) o reabrir (activa) una inscripcion de SU curso")
    public ResponseEntity<?> changeStatus(HttpServletRequest req, @PathVariable long id, @RequestBody Map<String, Object> body) {
        AuthenticatedUser u = user(req);
        String status = String.valueOf(body.getOrDefault("newStatus", ""));
        if (!DOCENT_STATUSES.contains(status)) return error(400, "El docente solo puede marcar 'completada' o 'activa'");
        return guarded(() -> {
            if (ownInscription(req, u, id) == null) return error(404, "No tiene una inscripcion con id " + id);
            return client.forward("inscription-service", urls.getInscriptionServiceUrl() + "/api/inscriptions/" + id + "/status",
                HttpMethod.PATCH, headers(req), json(Map.of("newStatus", status,
                    "reason", String.valueOf(body.getOrDefault("reason", "Cambio registrado por el docente " + u.username())))));
        });
    }

    // ================================================================ utilidades

    /** Curso del docente, o null si no existe o es de otro docente. */
    private JsonNode ownCourse(HttpServletRequest req, AuthenticatedUser u, long cursoId) {
        JsonNode c = getJson(req, "subject-service", urls.getSubjectServiceUrl() + "/api/courses/" + cursoId);
        return c != null && u.docentId() != null && c.path("docentId").asLong() == u.docentId() ? c : null;
    }

    /** Inscripcion de un curso del docente, o null. */
    private JsonNode ownInscription(HttpServletRequest req, AuthenticatedUser u, long inscriptionId) {
        JsonNode i = getJson(req, "inscription-service", urls.getInscriptionServiceUrl() + "/api/inscriptions/" + inscriptionId);
        return i != null && ownCourse(req, u, i.path("cursoId").asLong()) != null ? i : null;
    }

    /** GET que devuelve el JSON, o null si el modulo responde 4xx (no existe). 5xx/caida -> GatewayUnavailableException. */
    private JsonNode getJson(HttpServletRequest req, String service, String url) {
        ResponseEntity<byte[]> r = client.forward(service, url, HttpMethod.GET, headers(req), null);
        int s = r.getStatusCode().value();
        if (s >= 500) throw new GatewayUnavailableException(service, s, service + " respondio " + s);
        if (s >= 400 || r.getBody() == null) return null;
        try {
            return mapper.readTree(r.getBody());
        } catch (Exception e) {
            throw new GatewayUnavailableException(service, 502, "Respuesta invalida de " + service);
        }
    }

    /** Recorre las paginas de un listado (los modulos limitan pageSize a 20). */
    private ArrayNode fetchAllPages(HttpServletRequest req, String service, String baseUrl) {
        ArrayNode all = mapper.createArrayNode();
        for (int p = 0; p < 10; p++) {
            JsonNode page = getJson(req, service, baseUrl + "&pageSize=20&pageNumber=" + p);
            if (page == null) break;
            page.path("content").forEach(all::add);
            if (!page.path("hasNext").asBoolean(false)) break;
        }
        return all;
    }

    private static Double average(JsonNode grades) {
        if (!grades.isArray() || grades.isEmpty()) return null;
        double sum = 0;
        for (JsonNode g : grades) sum += g.path("value").asDouble();
        return Math.round(sum / grades.size() * 100.0) / 100.0;
    }

    private HttpHeaders headers(HttpServletRequest req) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        AuthenticatedUser u = user(req);
        h.set("X-User-Name", u.username());
        h.set("X-User-Role", u.role());
        return h;
    }

    private byte[] json(Object o) {
        try {
            return mapper.writeValueAsBytes(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static AuthenticatedUser user(HttpServletRequest req) {
        return (AuthenticatedUser) req.getAttribute(AuthenticatedUser.REQUEST_ATTRIBUTE);
    }

    private static ResponseEntity<?> error(int status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
            .body(("{\"error\":\"" + message.replace("\"", "'") + "\",\"codigo\":" + status + "}").getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<?> guarded(java.util.function.Supplier<ResponseEntity<?>> action) {
        try {
            return action.get();
        } catch (GatewayUnavailableException e) {
            return error(503, "Servicio no disponible: " + e.getService() + ". Intente de nuevo mas tarde");
        }
    }
}
