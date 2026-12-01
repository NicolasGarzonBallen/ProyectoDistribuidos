package com.example.apigateway.security;

/** Datos del usuario extraidos de un token JWT ya validado. */
public record AuthenticatedUser(String username, String role, Long studentId, Long docentId) {

    public static final String REQUEST_ATTRIBUTE = "gateway.authenticatedUser";

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    public boolean isStudent() {
        return "ESTUDIANTE".equals(role);
    }

    public boolean isDocent() {
        return "DOCENTE".equals(role);
    }
}
