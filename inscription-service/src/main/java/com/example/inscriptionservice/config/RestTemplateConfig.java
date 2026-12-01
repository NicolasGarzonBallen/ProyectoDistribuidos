package com.example.inscriptionservice.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;
import com.example.inscriptionservice.datalake.TraceIdInterceptor;
import java.time.Duration;

@Configuration
public class RestTemplateConfig {
    @Bean
    public RestTemplate restTemplate(RestTemplateBuilder builder,
                                     @Value("${services.http.read-timeout-seconds}") long readTimeoutSeconds) {
        return builder.setConnectTimeout(Duration.ofSeconds(5))
            .setReadTimeout(Duration.ofSeconds(readTimeoutSeconds))
            // reenvia x-trace-id a Estudiantes y Materias: el recorrido completo queda en el data lake
            .additionalInterceptors(new TraceIdInterceptor()).build();
    }
}
