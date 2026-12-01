package com.example.apigateway.datalake;

import com.example.apigateway.client.GatewayUnavailableException;
import com.example.apigateway.client.RetryableGatewayClient;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * /api/datalake/** (solo ADMIN: el JwtAuthFilter rechaza a los demas roles con 403) se reenvia al
 * recolector del data lake, que responde las consultas con DuckDB sobre los Parquet:
 * estado, particiones, consultas q1/q3/q7/q9, recorrido de un trace_id y procesar ahora.
 */
@Hidden
@RestController
public class DataLakeProxyController {

    private final RetryableGatewayClient client;
    private final String collectorUrl;

    public DataLakeProxyController(RetryableGatewayClient client, @Value("${datalake.collector-url:}") String collectorUrl) {
        this.client = client;
        this.collectorUrl = collectorUrl == null ? "" : collectorUrl.replaceAll("/$", "");
    }

    @RequestMapping("/api/datalake/**")
    public ResponseEntity<byte[]> proxy(HttpServletRequest request) throws IOException {
        if (collectorUrl.isEmpty()) {
            return json(503, "{\"error\":\"Data lake no configurado: falta DATALAKE_COLLECTOR_URL en el Gateway\"}");
        }
        String path = request.getRequestURI().substring("/api/datalake".length());
        String url = collectorUrl + "/api" + path + (request.getQueryString() != null ? "?" + request.getQueryString() : "");
        HttpHeaders headers = new HttpHeaders();
        if (request.getContentType() != null) headers.set(HttpHeaders.CONTENT_TYPE, request.getContentType());
        try {
            return client.forward("datalake-collector", url, HttpMethod.valueOf(request.getMethod()), headers,
                request.getInputStream().readAllBytes());
        } catch (GatewayUnavailableException e) {
            return json(503, "{\"error\":\"El recolector del data lake no responde\",\"codigo\":503}");
        }
    }

    private static ResponseEntity<byte[]> json(int status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body.getBytes(StandardCharsets.UTF_8));
    }
}
