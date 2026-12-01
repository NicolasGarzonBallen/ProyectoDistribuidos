package com.example.apigateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;
import com.example.apigateway.datalake.TraceIdInterceptor;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class RestTemplateConfig {
    @Bean
    public RestTemplate restTemplate(RestTemplateBuilder builder,
                                     @Value("${gateway.http.read-timeout-seconds}") long readTimeoutSeconds) {
        // Cliente HTTP del JDK: a diferencia de HttpURLConnection (el que usa RestTemplate por defecto)
        // si soporta PATCH, que el Gateway debe reenviar (p. ej. cambiar el estado de una inscripcion).
        // Timeout de conexion corto: si un modulo esta caido, fallamos rapido en cada intento.
        // Timeout de lectura mas largo: subidas de PDFs y arranque en frio de Code Engine.
        HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(readTimeoutSeconds));
        // x-trace-id en cada llamada a un modulo (trazabilidad del data lake)
        return builder.requestFactory(() -> factory).additionalInterceptors(new TraceIdInterceptor()).build();
    }
}
