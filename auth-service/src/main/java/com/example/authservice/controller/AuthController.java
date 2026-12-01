package com.example.authservice.controller;

import com.example.authservice.DTO.CreateUserDTO;
import com.example.authservice.DTO.LoginRequestDTO;
import com.example.authservice.DTO.PasswordChangeDTO;
import com.example.authservice.service.AuthService;
import com.example.authservice.service.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Endpoints de autenticacion. Detras del Gateway:
 *  - POST /api/auth/login es publico.
 *  - GET /api/auth/me requiere token (cualquier rol).
 *  - PUT /api/auth/me/password: cualquier rol cambia SU contrasena (exige la actual).
 *  - /api/auth/users/** solo ADMIN (la regla la aplica el Gateway).
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Auth", description = "Login, token JWT y administracion de usuarios")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;

    @PostMapping("/login")
    @Operation(summary = "Iniciar sesion: devuelve un token JWT firmado con vencimiento")
    public ResponseEntity<?> login(@RequestBody LoginRequestDTO request) {
        try {
            var result = authService.login(request);
            // el login no trae token: el usuario de la linea del data lake se toma de la respuesta
            com.example.authservice.datalake.DataLakeLogFilter.user(result.getUsername(), result.getRole());
            return ResponseEntity.ok(result);
        } catch (AuthService.InvalidCredentialsException e) {
            com.example.authservice.datalake.DataLakeLogFilter.errorType("CredencialesInvalidas");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/me")
    @Operation(summary = "Datos del usuario dueño del token")
    public ResponseEntity<?> me(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Token requerido"));
        }
        try {
            Claims claims = jwtService.parse(authorization.substring(7));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("username", claims.getSubject());
            body.put("role", claims.get("role"));
            body.put("studentId", claims.get("studentId"));
            body.put("docentId", claims.get("docentId"));
            body.put("expiresAt", claims.getExpiration());
            return ResponseEntity.ok(body);
        } catch (JwtException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Token invalido o vencido"));
        }
    }

    @PostMapping("/users")
    @Operation(summary = "Crear usuario (solo ADMIN). La contrasena se guarda con BCrypt")
    public ResponseEntity<?> createUser(@RequestBody CreateUserDTO dto) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(authService.createUser(dto));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/users")
    @Operation(summary = "Listar usuarios (solo ADMIN). Nunca devuelve hashes")
    public ResponseEntity<?> listUsers() {
        return ResponseEntity.ok(authService.listUsers());
    }

    @DeleteMapping("/users/{id}")
    @Operation(summary = "Eliminar usuario (solo ADMIN). No permite borrarse a si mismo ni al ultimo ADMIN")
    public ResponseEntity<?> deleteUser(@PathVariable Long id,
                                        @RequestHeader(value = "X-User-Name", required = false) String actingUser) {
        try {
            authService.deleteUser(id, actingUser);
            return ResponseEntity.noContent().build();
        } catch (AuthService.UserNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/users/{id}/password")
    @Operation(summary = "Restablecer la contrasena de un usuario (solo ADMIN)")
    public ResponseEntity<?> resetPassword(@PathVariable Long id, @RequestBody PasswordChangeDTO dto) {
        try {
            authService.resetPassword(id, dto.getNewPassword());
            return ResponseEntity.ok(Map.of("mensaje", "Contrasena restablecida"));
        } catch (AuthService.UserNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/me/password")
    @Operation(summary = "Cambiar la propia contrasena (cualquier rol). Exige la contrasena actual")
    public ResponseEntity<?> changeOwnPassword(@RequestHeader(value = "Authorization", required = false) String authorization,
                                               @RequestBody PasswordChangeDTO dto) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Token requerido"));
        }
        try {
            String username = jwtService.parse(authorization.substring(7)).getSubject();
            authService.changeOwnPassword(username, dto.getCurrentPassword(), dto.getNewPassword());
            return ResponseEntity.ok(Map.of("mensaje", "Contrasena actualizada"));
        } catch (JwtException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Token invalido o vencido"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
