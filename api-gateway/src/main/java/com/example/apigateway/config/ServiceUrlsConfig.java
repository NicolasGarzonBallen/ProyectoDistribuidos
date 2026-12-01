package com.example.apigateway.config;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * Centraliza las URLs de los 3 modulos, leidas desde el .env / variables de
 * entorno (nunca hardcodeadas). Funcionan igual si los modulos corren en
 * localhost o en cualquier otra direccion remota: solo es texto de una URL.
 */
@Getter
@Configuration
public class ServiceUrlsConfig {
    @Value("${gateway.services.student-url}")
    private String studentServiceUrl;

    @Value("${gateway.services.subject-url}")
    private String subjectServiceUrl;

    @Value("${gateway.services.inscription-url}")
    private String inscriptionServiceUrl;

    @Value("${gateway.services.auth-url}")
    private String authServiceUrl;
}
