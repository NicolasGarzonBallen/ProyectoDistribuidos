package com.example.apigateway.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;

/**
 * Toda peticion que el Gateway reenvia a un modulo pasa por aqui.
 *
 * Regla de reintento:
 *  - Si el modulo no responde (conexion rechazada, timeout) o responde con un
 *    error 5xx (esta saturado / cayendose), se reintenta.
 *  - Si el modulo SI responde, aunque sea con un 4xx (ej. 404 Not Found), esa
 *    es una respuesta valida del negocio y se devuelve tal cual, sin reintentar
 *    -- reintentar un 404 no lo va a convertir en 200.
 *  - Maximo 5 intentos, esperando 5 segundos entre cada uno (Thread.sleep),
 *    tal como pide el enunciado del laboratorio.
 *  - Si se agotan los intentos, se lanza GatewayUnavailableException, que el
 *    controlador convierte en una respuesta de error controlada (nunca un
 *    crash del Gateway).
 */
@Slf4j
@Component
public class RetryableGatewayClient {

    private final RestTemplate restTemplate;
    private final int maxAttempts;
    private final long intervalMillis;

    public RetryableGatewayClient(RestTemplate restTemplate,
                                   @Value("${gateway.retry.max-attempts}") int maxAttempts,
                                   @Value("${gateway.retry.interval-seconds}") long intervalSeconds) {
        this.restTemplate = restTemplate;
        this.maxAttempts = maxAttempts;
        this.intervalMillis = intervalSeconds * 1000L;
    }

    /**
     * Reenvia una peticion cruda (usada por el proxy de enrutamiento simple).
     * Devuelve la respuesta del modulo tal cual (headers, body, status) sin alterarla.
     */
    public ResponseEntity<byte[]> forward(String serviceName, String url, HttpMethod method,
                                           HttpHeaders headers, byte[] body) {
        String lastError = "sin detalle";
        int lastStatus = -1;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpEntity<byte[]> entity = new HttpEntity<>(body, headers);
                // URI.create: la query ya viene codificada del cliente; pasarla como String
                // haria que RestTemplate la codifique otra vez (%20 -> %2520) y los filtros fallarian.
                ResponseEntity<byte[]> response = restTemplate.exchange(URI.create(url), method, entity, byte[].class);
                // Se descarta el Transfer-Encoding del modulo: Tomcat agrega el suyo y una respuesta
                // con "chunked" duplicado es rechazada por el proxy de Code Engine.
                return ResponseEntity.status(response.getStatusCode())
                    .headers(cleanHeaders(response.getHeaders()))
                    .body(response.getBody());
            } catch (HttpClientErrorException e) {
                // 4xx: el modulo SI respondio. Es una respuesta de negocio valida, no un fallo.
                return ResponseEntity.status(e.getStatusCode())
                    .headers(cleanHeaders(e.getResponseHeaders()))
                    .body(e.getResponseBodyAsByteArray());
            } catch (HttpServerErrorException e) {
                // POST y PATCH no son idempotentes: si el modulo YA respondio (aunque sea 5xx),
                // repetirlos podria duplicar la operacion (ej. subir dos veces el mismo PDF).
                if (method == HttpMethod.POST || method == HttpMethod.PATCH) {
                    return ResponseEntity.status(e.getStatusCode())
                        .headers(cleanHeaders(e.getResponseHeaders()))
                        .body(e.getResponseBodyAsByteArray());
                }
                lastStatus = e.getStatusCode().value();
                lastError = e.getMessage();
                log.warn("[{}] intento {}/{} fallo con {} en {}", serviceName, attempt, maxAttempts, lastStatus, url);
                sleepBeforeRetry(attempt);
            } catch (ResourceAccessException e) {
                lastError = e.getMostSpecificCause().getMessage();
                log.warn("[{}] intento {}/{} sin respuesta ({}) en {}", serviceName, attempt, maxAttempts, lastError, url);
                sleepBeforeRetry(attempt);
            }
        }

        throw new GatewayUnavailableException(serviceName, lastStatus,
            "El servicio " + serviceName + " no respondio tras " + maxAttempts + " intentos. Ultimo detalle: " + lastError);
    }

    /** Variante tipada, usada por el endpoint de composicion /detalle. */
    public <T> T getForObject(String serviceName, String url, Class<T> responseType) {
        String lastError = "sin detalle";
        int lastStatus = -1;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return restTemplate.getForObject(url, responseType);
            } catch (HttpClientErrorException.NotFound e) {
                throw new GatewayUnavailableException(serviceName, 404,
                    "El servicio " + serviceName + " respondio 404 (recurso no encontrado) en " + url);
            } catch (HttpClientErrorException e) {
                throw new GatewayUnavailableException(serviceName, e.getStatusCode().value(),
                    "El servicio " + serviceName + " respondio " + e.getStatusCode().value() + " en " + url);
            } catch (HttpServerErrorException e) {
                lastStatus = e.getStatusCode().value();
                lastError = e.getMessage();
                log.warn("[{}] intento {}/{} fallo con {} en {}", serviceName, attempt, maxAttempts, lastStatus, url);
                sleepBeforeRetry(attempt);
            } catch (ResourceAccessException e) {
                lastError = e.getMostSpecificCause().getMessage();
                log.warn("[{}] intento {}/{} sin respuesta ({}) en {}", serviceName, attempt, maxAttempts, lastError, url);
                sleepBeforeRetry(attempt);
            }
        }

        throw new GatewayUnavailableException(serviceName, lastStatus,
            "El servicio " + serviceName + " no respondio tras " + maxAttempts + " intentos. Ultimo detalle: " + lastError);
    }

    private void sleepBeforeRetry(int attempt) {
        if (attempt < maxAttempts) {
            try {
                Thread.sleep(intervalMillis);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Reintento interrumpido", ie);
            }
        }
    }

    private HttpHeaders cleanHeaders(HttpHeaders original) {
        HttpHeaders headers = new HttpHeaders();
        if (original != null) {
            original.forEach((key, value) -> {
                // x-trace-id: el Gateway ya pone el suyo (es el mismo id); copiarlo lo duplicaria
                if (!key.equalsIgnoreCase("Transfer-Encoding") && !key.equalsIgnoreCase("Connection")
                        && !key.equalsIgnoreCase("Keep-Alive") && !key.equalsIgnoreCase("x-trace-id")) {
                    headers.put(key, value);
                }
            });
        }
        return headers;
    }
}
