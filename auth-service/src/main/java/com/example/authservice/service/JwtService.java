package com.example.authservice.service;

import com.example.authservice.model.AppUser;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/** Emite y valida tokens JWT firmados con HS256 y con vencimiento. */
@Service
public class JwtService {

    private final SecretKey key;
    private final long expirationSeconds;

    public JwtService(@Value("${security.jwt.secret}") String secret,
                      @Value("${security.jwt.expiration-minutes}") long expirationMinutes) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("JWT_SECRET debe tener al menos 32 caracteres");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationSeconds = expirationMinutes * 60;
    }

    public String generate(AppUser user) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
            .subject(user.getUsername())
            .issuer("auth-service")
            .claim("role", user.getRole().name())
            .issuedAt(Date.from(now))
            .expiration(Date.from(now.plusSeconds(expirationSeconds)));
        if (user.getStudentId() != null) {
            builder.claim("studentId", user.getStudentId());
        }
        if (user.getDocentId() != null) {
            builder.claim("docentId", user.getDocentId());
        }
        return builder.signWith(key).compact();
    }

    /** Lanza JwtException si la firma no coincide o el token vencio. */
    public Claims parse(String token) {
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }

    public long getExpirationSeconds() {
        return expirationSeconds;
    }
}
