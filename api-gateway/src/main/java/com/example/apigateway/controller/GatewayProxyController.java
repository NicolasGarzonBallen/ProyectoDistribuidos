package com.example.apigateway.controller;

import com.example.apigateway.cache.CacheService;
import com.example.apigateway.client.GatewayUnavailableException;
import com.example.apigateway.client.RetryableGatewayClient;
import com.example.apigateway.datalake.DataLakeLogFilter;
import com.example.apigateway.config.ServiceUrlsConfig;
import com.example.apigateway.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Enrutamiento simple por prefijo de path. NO tiene Swagger propio (es solo
 * un proxy transparente, tal como aclara el enunciado del laboratorio) --
 * el contrato real de cada recurso ya esta documentado en el Swagger de su
 * modulo correspondiente.
 *
 * Reenvia metodo HTTP, todos los query params y el body sin alterarlos (incluido
 * multipart/form-data de fotos y PDFs); solo traduce el prefijo en español
 * (estudiantes/materias/inscripciones) al modulo ingles real que lo atiende.
 *
 * Cache (cache-aside) SOLO para lecturas del catalogo de Materias:
 *   GET /api/materias, /api/materias/{id}, /api/materias/docents/...
 * NO se cachean:
 *   - /api/materias/courses/** : traen cupos (enrolledCount/availableSlots), que cambian
 *     con cada inscripcion SIN pasar por el Gateway (inscription-service llama directo
 *     a subject-service). Un cupo cacheado permitiria mostrar cupos que ya no existen.
 *   - /api/materias/{id}/files : traen URLs firmadas que vencen.
 *   - Inscripciones ni ninguna escritura.
 * Cualquier POST/PUT/PATCH/DELETE sobre /api/materias/** que el modulo no rechace (no 4xx) invalida el
 * cache de Materias, DESPUES de la respuesta del modulo (B3: despues del commit).
 */
@Hidden
@RestController
@RequiredArgsConstructor
public class GatewayProxyController {

    private static final String MATERIAS_CACHE = "materias";
    private static final Set<String> NOT_FORWARDED_HEADERS = Set.of(
        "host", "content-length", "origin", "x-user-name", "x-user-role", "x-student-id", "x-request-id", "x-trace-id",
        // Cabeceras de conexion (hop-by-hop): no se reenvian y el cliente HTTP del JDK las prohibe
        "connection", "keep-alive", "upgrade", "expect", "te", "trailer", "transfer-encoding", "proxy-connection", "http2-settings");

    private final RetryableGatewayClient gatewayClient;
    private final ServiceUrlsConfig serviceUrls;
    private final CacheService cacheService;

    @RequestMapping("/api/auth/**")
    public ResponseEntity<byte[]> routeToAuth(HttpServletRequest request) throws IOException {
        return proxy(request, "auth-service", serviceUrls.getAuthServiceUrl(), "/api/auth", "/api/auth");
    }

    @RequestMapping("/api/estudiantes/**")
    public ResponseEntity<byte[]> routeToStudents(HttpServletRequest request) throws IOException {
        // Recursos del modulo Estudiantes que no cuelgan de /students: programas y documentos
        String path = request.getRequestURI();
        if (path.startsWith("/api/estudiantes/programas")) {
            return proxy(request, "student-service", serviceUrls.getStudentServiceUrl(), "/api/estudiantes/programas", "/api/programs");
        }
        if (path.startsWith("/api/estudiantes/documentos")) {
            return proxy(request, "student-service", serviceUrls.getStudentServiceUrl(), "/api/estudiantes/documentos", "/api/documents");
        }
        return proxy(request, "student-service", serviceUrls.getStudentServiceUrl(),
            "/api/estudiantes", "/api/students");
    }

    @RequestMapping({"/api/materias", "/api/materias/**"})
    public ResponseEntity<byte[]> routeToSubjects(HttpServletRequest request) throws IOException {
        String path = request.getRequestURI();
        String gatewayPrefix = path.startsWith("/api/materias/courses") ? "/api/materias/courses" :
            path.startsWith("/api/materias/docents") ? "/api/materias/docents" :
            path.startsWith("/api/materias/subjects") ? "/api/materias/subjects" : "/api/materias";
        String targetPrefix = gatewayPrefix.endsWith("/courses") ? "/api/courses" :
            gatewayPrefix.endsWith("/docents") ? "/api/docents" : "/api/subjects";

        if ("GET".equals(request.getMethod()) && isCacheable(path)) {
            return cachedProxy(request, gatewayPrefix, targetPrefix);
        }

        ResponseEntity<byte[]> response = proxy(request, "subject-service", serviceUrls.getSubjectServiceUrl(),
            gatewayPrefix, targetPrefix);
        // B3: se invalida DESPUES de que el modulo respondio (su transaccion ya hizo commit), nunca antes.
        // Tambien con 5xx: el resultado es incierto (pudo haber hecho commit) e invalidar de mas no hace dano.
        // Con 4xx no se invalida: el modulo rechazo la escritura y no cambio nada.
        int status = response.getStatusCode().value();
        if (!"GET".equals(request.getMethod()) && (status < 400 || status >= 500)) {
            cacheService.invalidate(MATERIAS_CACHE, request.getMethod() + " " + request.getRequestURI() + " -> " + status
                + " [trace=" + request.getAttribute(DataLakeLogFilter.TRACE_ATTRIBUTE) + "]");
        }
        return response;
    }

    @RequestMapping("/api/inscripciones/**")
    public ResponseEntity<byte[]> routeToInscriptions(HttpServletRequest request) throws IOException {
        // Las notas se borran por su propio id: /api/grades/{id}
        if (request.getRequestURI().startsWith("/api/inscripciones/notas")) {
            return proxy(request, "inscription-service", serviceUrls.getInscriptionServiceUrl(), "/api/inscripciones/notas", "/api/grades");
        }
        return proxy(request, "inscription-service", serviceUrls.getInscriptionServiceUrl(),
            "/api/inscripciones", "/api/inscriptions");
    }

    private boolean isCacheable(String path) {
        return !path.startsWith("/api/materias/courses") && !path.contains("/files");
    }

    /** Patron cache-aside: 1) buscar en Redis, 2) si no esta, ir al modulo y guardar con TTL. */
    private ResponseEntity<byte[]> cachedProxy(HttpServletRequest request, String gatewayPrefix,
                                               String targetPrefix) throws IOException {
        long start = System.nanoTime();

        // Para medir "sin cache" con la misma ruta: cabecera X-Cache-Bypass: true
        if ("true".equalsIgnoreCase(request.getHeader("X-Cache-Bypass"))) {
            cacheService.recordBypass();
            ResponseEntity<byte[]> response = proxy(request, "subject-service", serviceUrls.getSubjectServiceUrl(),
                gatewayPrefix, targetPrefix);
            return withCacheHeaders(response, "BYPASS", null, start);
        }

        long version = cacheService.currentVersion(MATERIAS_CACHE);
        String key = null;
        if (version >= 0) {
            // La clave incluye version + path + TODOS los query params ordenados
            // (paginacion, orden y filtros), para que cada consulta tenga su entrada.
            key = "gw:" + MATERIAS_CACHE + ":v" + version + ":" + request.getRequestURI() + "?" + canonicalQuery(request);
            var cached = cacheService.get(key);
            if (cached.isPresent()) {
                cacheService.recordHit();
                ResponseEntity<byte[]> hit = ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(cached.get().getBytes(StandardCharsets.UTF_8));
                return withCacheHeaders(hit, "HIT", null, start);
            }
        }

        cacheService.recordMiss();
        ResponseEntity<byte[]> response = proxy(request, "subject-service", serviceUrls.getSubjectServiceUrl(),
            gatewayPrefix, targetPrefix);
        if (key != null && response.getStatusCode() == HttpStatus.OK && response.getBody() != null) {
            cacheService.put(key, new String(response.getBody(), StandardCharsets.UTF_8));
        }
        String detail = cacheService.isConfigured() ? (version < 0 ? "redis-unavailable" : null) : "cache-disabled";
        return withCacheHeaders(response, "MISS", detail, start);
    }

    private ResponseEntity<byte[]> withCacheHeaders(ResponseEntity<byte[]> response, String cacheStatus,
                                                    String detail, long startNanos) {
        HttpHeaders headers = new HttpHeaders();
        response.getHeaders().forEach((name, values) -> {
            if (!name.equalsIgnoreCase("Transfer-Encoding") && !name.equalsIgnoreCase("Content-Length")) {
                headers.put(name, values);
            }
        });
        headers.set("X-Cache", cacheStatus);
        if (detail != null) headers.set("X-Cache-Detail", detail);
        headers.set("X-Response-Time-Ms", String.valueOf((System.nanoTime() - startNanos) / 1_000_000));
        return ResponseEntity.status(response.getStatusCode()).headers(headers).body(response.getBody());
    }

    private String canonicalQuery(HttpServletRequest request) {
        return new TreeMap<>(request.getParameterMap()).entrySet().stream()
            .map(e -> e.getKey() + "=" + String.join(",", e.getValue()))
            .collect(Collectors.joining("&"));
    }

    private ResponseEntity<byte[]> proxy(HttpServletRequest request, String serviceName,
                                          String baseUrl, String gatewayPrefix,
                                          String targetPrefix) throws IOException {
        String fullPath = request.getRequestURI();
        String remainder = fullPath.substring(gatewayPrefix.length()); // ej. "/students/5"
        String queryString = request.getQueryString();

        String targetUrl = baseUrl + targetPrefix + remainder +
            (queryString != null ? "?" + queryString : "");

        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        HttpHeaders headers = copyHeaders(request);
        byte[] body = request.getInputStream().readAllBytes();

        try {
            return gatewayClient.forward(serviceName, targetUrl, method, headers, body);
        } catch (GatewayUnavailableException e) {
            return buildUnavailableResponse(e);
        }
    }

    private HttpHeaders copyHeaders(HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        Enumeration<String> headerNames = request.getHeaderNames();
        if (headerNames != null) {
            Collections.list(headerNames).forEach(name -> {
                if (!NOT_FORWARDED_HEADERS.contains(name.toLowerCase())) {
                    Collections.list(request.getHeaders(name)).forEach(value -> headers.add(name, value));
                }
            });
        }
        // Trazabilidad: TraceIdInterceptor agrega x-trace-id a la llamada; el modulo registra el mismo id.
        // Identidad ya validada por el Gateway (los clientes no pueden falsificarla:
        // las cabeceras X-User-* entrantes se descartan arriba).
        if (request.getAttribute(AuthenticatedUser.REQUEST_ATTRIBUTE) instanceof AuthenticatedUser user) {
            headers.set("X-User-Name", user.username());
            headers.set("X-User-Role", user.role());
            if (user.studentId() != null) headers.set("X-Student-Id", user.studentId().toString());
        }
        return headers;
    }

    private ResponseEntity<byte[]> buildUnavailableResponse(GatewayUnavailableException e) {
        String message = String.format(
            "{\"error\":\"Servicio no disponible\",\"servicio\":\"%s\",\"codigo\":%d," +
            "\"mensaje\":\"%s\",\"sugerencia\":\"Por favor intente nuevamente mas tarde\"}",
            e.getService(), e.getLastKnownStatus() > 0 ? e.getLastKnownStatus() : 503,
            e.getMessage().replace("\"", "'"));
        return ResponseEntity.status(503)
            .contentType(MediaType.APPLICATION_JSON)
            .body(message.getBytes(StandardCharsets.UTF_8));
    }
}
