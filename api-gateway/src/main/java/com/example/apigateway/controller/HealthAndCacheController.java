package com.example.apigateway.controller;

import com.example.apigateway.cache.CacheService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@Tag(name = "Salud y cache", description = "Estado del Gateway y estadisticas del cache")
public class HealthAndCacheController {

    private final CacheService cacheService;

    @GetMapping("/api/health")
    @Operation(summary = "Salud del Gateway (publico). Si Redis esta caido el Gateway sigue UP: solo pierde el cache")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("redis", cacheService.status());
        body.put("time", Instant.now().toString());
        return body;
    }

    @GetMapping("/api/cache/stats")
    @Operation(summary = "Aciertos, fallos y hit ratio del cache (solo ADMIN)")
    public Map<String, Object> stats() {
        return cacheService.stats();
    }

    @PostMapping("/api/cache/stats/reset")
    @Operation(summary = "Reinicia los contadores del cache antes de una medicion (solo ADMIN)")
    public ResponseEntity<Map<String, Object>> reset() {
        cacheService.resetStats();
        return ResponseEntity.ok(cacheService.stats());
    }

    @PostMapping("/api/cache/simulate-outage")
    @Operation(summary = "Prueba B3 (solo ADMIN): el Gateway actua como si Redis estuviera caido durante N segundos",
        description = "El Redis administrado de IBM Cloud no se puede apagar; esto inyecta el fallo sin reiniciar el "
            + "Gateway. seconds=0 termina la caida simulada.")
    public ResponseEntity<Map<String, Object>> simulateOutage(@RequestParam(defaultValue = "60") long seconds) {
        cacheService.simulateOutage(seconds);
        return ResponseEntity.ok(cacheService.stats());
    }
}
