package com.example.apigateway.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.example.apigateway.datalake.DataLakeLogFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Valida el token (firma y vencimiento) ANTES de enrutar y aplica las reglas por rol.
 *
 *  - Publicos: POST /api/auth/login, /actuator/health/**, /api/health (y Swagger si PUBLIC_DOCS=true).
 *  - Sin token o token invalido/vencido -> 401.
 *  - Con token pero sin permiso -> 403.
 *
 * Reglas de autorizacion (el Gateway es el unico punto de entrada, asi que aqui se decide todo):
 *  - ADMIN: todo.
 *  - Cualquier rol autenticado: GET /api/auth/me, PUT /api/auth/me/password y lectura (GET) del
 *    catalogo /api/materias/** (materias, cursos con cupos, PDFs), excepto /api/materias/docents/**
 *    (datos de contratacion y salario: solo ADMIN).
 *  - ESTUDIANTE: lee su propio /api/estudiantes/{suId}/** (incluido /detalle), actualiza SU contacto
 *    y SU foto, y usa el autoservicio /api/mi/** (inscribirse, cancelar). No ve a otros estudiantes.
 *  - DOCENTE: usa /api/docente/** (sus cursos, sus inscritos, notas). El Gateway verifica en cada
 *    peticion que el curso sea suyo.
 */
@Component
@Order(2)
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final Pattern OWN_STUDENT_PATH = Pattern.compile("^/api/estudiantes/(\\d+)(/.*)?$");

    private final SecretKey key;
    private final boolean publicDocs;

    public JwtAuthFilter(@Value("${security.jwt.secret}") String secret,
                         @Value("${gateway.public-docs}") boolean publicDocs) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("JWT_SECRET debe tener al menos 32 caracteres");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.publicDocs = publicDocs;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        String method = request.getMethod();

        // Las reglas se evaluan sobre el path crudo: se rechazan rutas con "..", ";" o
        // caracteres codificados para que nadie salte de su /estudiantes/{id} a otro.
        if (path.contains("..") || path.contains(";") || path.contains("%") || path.contains("//")) {
            reject(response, 400, "Ruta invalida", "La ruta contiene secuencias no permitidas");
            return;
        }

        if ("OPTIONS".equals(method) || isPublic(path, method)) {
            chain.doFilter(request, response);
            return;
        }

        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            request.setAttribute(DataLakeLogFilter.ERROR_TYPE_ATTRIBUTE, "SinToken");
            reject(response, 401, "No autenticado", "Falta el token. Inicie sesion en POST /api/auth/login");
            return;
        }

        AuthenticatedUser user;
        try {
            Claims claims = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(authorization.substring(7).trim()).getPayload();
            Object sid = claims.get("studentId");
            Object did = claims.get("docentId");
            user = new AuthenticatedUser(claims.getSubject(), claims.get("role", String.class),
                sid instanceof Number n ? n.longValue() : null,
                did instanceof Number d ? d.longValue() : null);
        } catch (ExpiredJwtException e) {
            request.setAttribute(DataLakeLogFilter.ERROR_TYPE_ATTRIBUTE, "TokenVencido");
            reject(response, 401, "No autenticado", "El token vencio. Inicie sesion de nuevo");
            return;
        } catch (JwtException | IllegalArgumentException e) {
            request.setAttribute(DataLakeLogFilter.ERROR_TYPE_ATTRIBUTE, "TokenInvalido");
            reject(response, 401, "No autenticado", "Token invalido (firma incorrecta o mal formado)");
            return;
        }

        request.setAttribute(DataLakeLogFilter.USER_ATTRIBUTE, user.username());
        request.setAttribute(DataLakeLogFilter.ROLE_ATTRIBUTE, user.role());
        if (!isAllowed(user, method, path)) {
            request.setAttribute(DataLakeLogFilter.ERROR_TYPE_ATTRIBUTE, "RolSinPermiso");
            reject(response, 403, "Prohibido",
                "El rol " + user.role() + " no tiene permiso para " + method + " " + path);
            return;
        }

        request.setAttribute(AuthenticatedUser.REQUEST_ATTRIBUTE, user);
        chain.doFilter(request, response);
    }

    private boolean isPublic(String path, String method) {
        if ("POST".equals(method) && "/api/auth/login".equals(path)) return true;
        if (path.startsWith("/actuator/health") || "/api/health".equals(path)) return true;
        return publicDocs && (path.startsWith("/swagger-ui") || path.startsWith("/api-docs") || path.startsWith("/v3/api-docs"));
    }

    private boolean isAllowed(AuthenticatedUser user, String method, String path) {
        if (user.isAdmin()) return true;
        boolean get = "GET".equals(method);

        // Comun a todos los roles
        if (get && path.equals("/api/auth/me")) return true;
        if ("PUT".equals(method) && path.equals("/api/auth/me/password")) return true;
        if (get && (path.equals("/api/materias") || path.startsWith("/api/materias/"))) {
            return !path.startsWith("/api/materias/docents");
        }

        if (user.isStudent()) {
            if (path.equals("/api/mi") || path.startsWith("/api/mi/")) return true;
            Matcher m = OWN_STUDENT_PATH.matcher(path);
            if (!m.matches() || user.studentId() == null || Long.parseLong(m.group(1)) != user.studentId()) return false;
            String rest = m.group(2) == null ? "" : m.group(2);
            if (get) return true;
            if (rest.equals("/contact")) return "POST".equals(method) || "PUT".equals(method);
            return rest.equals("/photo") && "POST".equals(method);
        }
        if (user.isDocent()) {
            return path.startsWith("/api/docente/") && user.docentId() != null;
        }
        return false;
    }

    private void reject(HttpServletResponse response, int status, String error, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\":\"" + error + "\",\"codigo\":" + status + ",\"mensaje\":\"" + message + "\"}");
    }
}
