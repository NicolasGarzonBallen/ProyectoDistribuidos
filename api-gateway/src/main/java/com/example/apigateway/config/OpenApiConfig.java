package com.example.apigateway.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    public OpenAPI apiGatewayOpenAPI() {
        return new OpenAPI().info(new Info()
            .title("API Gateway")
            .description("""
                Punto de entrada unico a los 4 modulos (Autenticacion, Estudiantes, Materias, Inscripciones).

                Enrutamiento simple por prefijo (no documentado aqui porque es solo un proxy):
                  /api/auth/**          -> auth-service
                  /api/estudiantes/**   -> student-service
                  /api/materias/**      -> subject-service   (lecturas cacheadas en Redis, cabecera X-Cache)
                  /api/inscripciones/** -> inscription-service

                Seguridad: todas las rutas exigen 'Authorization: Bearer <token>' salvo
                POST /api/auth/login y los endpoints de salud. Sin token: 401. Sin permiso: 403.

                Endpoint de composicion (BFF): GET /api/estudiantes/{id}/detalle
                """)
            .version("v2.0"))
            .components(new Components().addSecuritySchemes("bearer",
                new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
            .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
