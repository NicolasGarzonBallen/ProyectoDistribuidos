package com.example.authservice.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    public OpenAPI authServiceOpenAPI() {
        return new OpenAPI().info(new Info()
            .title("Auth Service API")
            .description("Modulo Autenticacion: usuarios, roles (ADMIN, ESTUDIANTE), contrasenas con BCrypt " +
                         "y emision de tokens JWT firmados (HS256) con vencimiento. Laboratorio 4.")
            .version("v1.0"));
    }
}
