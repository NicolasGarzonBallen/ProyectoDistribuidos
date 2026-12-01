package com.example.inscriptionservice.datalake;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Middleware del data lake: al terminar de responder, emite UNA linea JSON por peticion con los campos
 * de la guia (ts UTC, service, instance, trace_id, method, path, query, status, latency_ms, user_id, role,
 * idempotency_key, error_type, request_body).
 *
 *  - trace_id: se toma del encabezado x-trace-id (lo crea el Gateway) o se genera; se devuelve en la
 *    respuesta y TraceIdInterceptor lo reenvia en cada llamada a otro modulo.
 *  - La linea completa (con el cuerpo) va SOLO al recolector, que la deja en raw/ y la limpia segun
 *    redaction_policy.json. A la salida estandar (logs de la plataforma) se imprime sin el cuerpo.
 *  - Defensa en profundidad: aqui ya se quitan contrasenas y tokens, y no se registra el cuerpo de
 *    /login ni de los cambios de contrasena. Lo que nunca se registra no puede filtrarse.
 *  - El log NUNCA rompe la peticion: cualquier error al registrar se ignora.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class DataLakeLogFilter extends OncePerRequestFilter {

    public static final String TRACE_ATTRIBUTE = "datalake.traceId";
    public static final String ERROR_TYPE_ATTRIBUTE = "datalake.errorType";
    public static final String USER_ATTRIBUTE = "datalake.userId";
    public static final String ROLE_ATTRIBUTE = "datalake.role";
    public static final String TRACE_HEADER = "x-trace-id";
    public static final String ERROR_TYPE_HEADER = "x-error-type";

    private static final Pattern VALID_TRACE = Pattern.compile("^[A-Za-z0-9-]{8,64}$");
    private static final Set<String> SENSITIVE = Set.of("password", "newpassword", "currentpassword", "confirm",
        "token", "accesstoken", "authorization", "secret");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_BODY = 16 * 1024;

    private final String service;
    private final String instance;
    private final DataLakeShipper shipper;
    private final ObjectMapper mapper;

    public DataLakeLogFilter(@Value("${datalake.service-name}") String service,
                             @Value("${HOSTNAME:local}") String instance,
                             DataLakeShipper shipper, ObjectMapper mapper) {
        this.service = service;
        this.instance = instance;
        this.shipper = shipper;
        this.mapper = mapper;
    }

    /** Lo llaman los manejadores de errores: motivo de negocio (CupoAgotado, EstudianteNoExiste...). */
    public static void errorType(String type) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) return;
        attrs.setAttribute(ERROR_TYPE_ATTRIBUTE, type, RequestAttributes.SCOPE_REQUEST);
        // Tambien en la respuesta: asi el Gateway registra el mismo motivo en su linea (no solo "Conflicto")
        if (attrs instanceof ServletRequestAttributes sra && sra.getResponse() != null && !sra.getResponse().isCommitted()) {
            sra.getResponse().setHeader(ERROR_TYPE_HEADER, type);
        }
    }

    /** Usuario que hizo la peticion cuando no viene en los encabezados (p. ej. el login exitoso). */
    public static void user(String userId, String role) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) return;
        attrs.setAttribute(USER_ATTRIBUTE, userId, RequestAttributes.SCOPE_REQUEST);
        if (role != null) attrs.setAttribute(ROLE_ATTRIBUTE, role, RequestAttributes.SCOPE_REQUEST);
    }

    /** trace_id de la peticion en curso (para reenviarlo), o null. */
    public static String currentTraceId() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        return attrs == null ? null : (String) attrs.getAttribute(TRACE_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = request.getRequestURI();
        return p.startsWith("/actuator") || p.startsWith("/swagger") || p.startsWith("/api-docs") || p.startsWith("/v3/api-docs");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long t0 = System.nanoTime();
        String incoming = request.getHeader(TRACE_HEADER);
        String trace = incoming != null && VALID_TRACE.matcher(incoming).matches() ? incoming : newTraceId();
        request.setAttribute(TRACE_ATTRIBUTE, trace);
        response.setHeader(TRACE_HEADER, trace);
        ContentCachingRequestWrapper wrapped = new ContentCachingRequestWrapper(request, MAX_BODY);
        try {
            chain.doFilter(wrapped, response);
        } finally {
            if (!"OPTIONS".equals(request.getMethod())) {
                emit(wrapped, response, trace, (System.nanoTime() - t0) / 1_000_000);
            }
        }
    }

    private void emit(ContentCachingRequestWrapper request, HttpServletResponse response, String trace, long latencyMs) {
        try {
            String path = request.getRequestURI();
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
            line.put("service", service);
            line.put("instance", instance);
            line.put("trace_id", trace);
            line.put("method", request.getMethod());
            line.put("path", path);
            line.put("query", request.getQueryString());
            line.put("status", response.getStatus());
            line.put("latency_ms", latencyMs);
            Object user = request.getAttribute(USER_ATTRIBUTE);
            Object role = request.getAttribute(ROLE_ATTRIBUTE);
            line.put("user_id", user != null ? user : request.getHeader("X-User-Name"));
            line.put("role", role != null ? role : request.getHeader("X-User-Role"));
            line.put("idempotency_key", request.getHeader("Idempotency-Key"));
            Object errorType = request.getAttribute(ERROR_TYPE_ATTRIBUTE);
            if (errorType == null) errorType = response.getHeader(ERROR_TYPE_HEADER);   // motivo que informo el modulo
            line.put("error_type", errorType != null ? errorType : defaultErrorType(response.getStatus()));

            System.out.println(mapper.writeValueAsString(line));   // salida estandar: una linea JSON, sin el cuerpo
            line.put("request_body", body(request, path));
            shipper.ship(line);
        } catch (Exception ignored) {
            // el log NUNCA debe romper la peticion
        }
    }

    private Object body(ContentCachingRequestWrapper request, String path) {
        if (path.endsWith("/login") || path.contains("password")) return null;   // nunca se registra
        String ct = Optional.ofNullable(request.getContentType()).orElse("").toLowerCase();
        byte[] raw = request.getContentAsByteArray();
        if (ct.isEmpty() && raw.length == 0) return null;
        if (ct.startsWith("multipart/") || ct.startsWith("image/") || ct.contains("pdf") || ct.contains("octet-stream")) {
            return "<binario>";
        }
        if (!ct.contains("json")) return raw.length == 0 ? null : "<no-json>";
        if (raw.length == 0) return null;
        if (raw.length >= MAX_BODY) return "<demasiado-grande>";
        try {
            return scrub(mapper.readValue(new String(raw, StandardCharsets.UTF_8), Object.class));
        } catch (Exception e) {
            return "<no-json>";
        }
    }

    @SuppressWarnings("unchecked")
    private Object scrub(Object node) {
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            ((Map<String, Object>) m).forEach((k, v) -> {
                if (!SENSITIVE.contains(k.toLowerCase())) out.put(k, scrub(v));
            });
            return out;
        }
        if (node instanceof List<?> l) return l.stream().map(this::scrub).toList();
        return node;
    }

    private static String defaultErrorType(int status) {
        return switch (status / 100) {
            case 2, 3 -> null;
            default -> switch (status) {
                case 400 -> "SolicitudInvalida";
                case 401 -> "NoAutenticado";
                case 403 -> "Prohibido";
                case 404 -> "NoEncontrado";
                case 409 -> "Conflicto";
                case 413 -> "ArchivoMuyGrande";
                case 415 -> "TipoNoSoportado";
                case 422 -> "NoProcesable";
                case 503 -> "ModuloNoDisponible";
                default -> status >= 500 ? "ErrorServidor" : "Error" + status;
            };
        };
    }

    private static String newTraceId() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
