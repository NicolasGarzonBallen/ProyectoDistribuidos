package com.example.apigateway.cache;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.SslOptions;
import io.lettuce.core.SslVerifyMode;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Cache compartido en Redis administrado (IBM Cloud Databases for Redis).
 *
 * Tolerancia a fallos: TODA operacion contra Redis tiene un timeout corto y
 * cualquier error se trata como "no hay cache" (la peticion sigue hacia el
 * modulo, solo que mas lenta). Tras un fallo, Redis no se vuelve a intentar
 * durante REDIS_COOLDOWN_SECONDS para no sumar el timeout a cada peticion.
 *
 * Invalidacion por version: la clave incluye "v{n}"; una escritura hace INCR
 * de la version y todas las claves viejas dejan de usarse (y expiran por TTL).
 */
@Slf4j
@Service
public class CacheService {

    private final RedisClient client;
    private final long ttlSeconds;
    private final long cooldownMillis;
    private volatile StatefulRedisConnection<String, String> connection;
    private volatile long unavailableUntil = 0;
    private volatile String lastError = null;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong bypasses = new AtomicLong();
    private final AtomicLong redisErrors = new AtomicLong();
    private final AtomicLong invalidations = new AtomicLong();
    private final AtomicLong lostInvalidations = new AtomicLong();
    private final AtomicLong recoveredInvalidations = new AtomicLong();
    private final Set<String> pendingInvalidations = ConcurrentHashMap.newKeySet();
    private volatile long forcedDownUntil = 0;

    public CacheService(@Value("${gateway.cache.redis-url}") String redisUrl,
                        @Value("${gateway.cache.redis-ca-cert-base64}") String caCertBase64,
                        @Value("${gateway.cache.ttl-seconds}") long ttlSeconds,
                        @Value("${gateway.cache.timeout-millis}") long timeoutMillis,
                        @Value("${gateway.cache.cooldown-seconds}") long cooldownSeconds) {
        this.ttlSeconds = ttlSeconds;
        this.cooldownMillis = cooldownSeconds * 1000;

        if (redisUrl == null || redisUrl.isBlank()) {
            log.warn("REDIS_URL vacio: el Gateway funciona SIN cache");
            this.client = null;
            return;
        }

        Duration timeout = Duration.ofMillis(timeoutMillis);
        RedisURI uri = RedisURI.create(redisUrl.trim());
        uri.setTimeout(timeout);

        ClientOptions.Builder options = ClientOptions.builder()
            .autoReconnect(true)
            // Si la conexion esta caida, fallar de inmediato en vez de encolar comandos.
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
            .timeoutOptions(TimeoutOptions.enabled(timeout));

        if (uri.isSsl()) {
            if (caCertBase64 != null && !caCertBase64.isBlank()) {
                // IBM Cloud Databases usa una CA propia: se confia solo en ese certificado.
                byte[] pem = Base64.getDecoder().decode(caCertBase64.trim());
                options.sslOptions(SslOptions.builder().jdkSslProvider()
                    .trustManager(() -> new ByteArrayInputStream(pem)).build());
            } else {
                log.warn("Redis con TLS pero sin REDIS_CA_CERT_BASE64: se cifra el trafico sin verificar el certificado");
                uri.setVerifyPeer(SslVerifyMode.NONE);
            }
        }

        this.client = RedisClient.create(uri);
        this.client.setOptions(options.build());
        log.info("Cache Redis configurado en {}:{} (TLS={}, TTL={} s)", uri.getHost(), uri.getPort(), uri.isSsl(), ttlSeconds);
    }

    public boolean isConfigured() {
        return client != null;
    }

    /**
     * Version actual del espacio de claves; -1 si Redis no esta disponible.
     * B3: antes de leer, aplica las invalidaciones que quedaron pendientes por una caida de Redis.
     * Asi, apenas Redis vuelve, ninguna lectura puede servir un dato cacheado antes de la escritura.
     */
    public long currentVersion(String namespace) {
        applyPendingInvalidations();
        return execute(cmd -> {
            String v = cmd.get(versionKey(namespace));
            return v == null ? 0L : Long.parseLong(v);
        }, -1L);
    }

    public Optional<String> get(String key) {
        return Optional.ofNullable(execute(cmd -> cmd.get(key), null));
    }

    public void put(String key, String value) {
        execute(cmd -> cmd.setex(key, ttlSeconds, value), null);
    }

    /**
     * B3 - Invalida todo lo cacheado de un recurso subiendo su version (INCR atomico).
     * El Gateway la llama DESPUES de que el modulo respondio, es decir, despues del commit en la base.
     *
     * Por que la version evita la carrera "lector lento": un lector que leyo la version vN, pidio el dato
     * viejo al modulo ANTES del commit y lo guarda DESPUES del INCR, lo guarda bajo la clave vN, que ya
     * nadie consulta (las lecturas nuevas usan vN+1). El dato viejo nunca se vuelve a servir.
     *
     * Si Redis no esta disponible, la invalidacion se pierde: se registra en el log, se cuenta y queda
     * PENDIENTE para aplicarse en cuanto Redis vuelva. En el peor caso (el Gateway se reinicia y pierde
     * la marca) los datos viejos duran como maximo el TTL.
     */
    public void invalidate(String namespace, String reason) {
        Long newVersion = execute(cmd -> cmd.incr(versionKey(namespace)), null);
        if (newVersion != null) {
            invalidations.incrementAndGet();
            pendingInvalidations.remove(namespace);
            log.info("Cache invalidado para '{}' (nueva version v{}) tras {}", namespace, newVersion, reason);
        } else if (client != null) {
            lostInvalidations.incrementAndGet();
            pendingInvalidations.add(namespace);
            log.warn("INVALIDACION NO APLICADA para '{}' tras {}: Redis no disponible ({}). Queda pendiente; "
                + "en el peor caso los datos viejos duran como maximo TTL={} s", namespace, reason, lastError, ttlSeconds);
        }
    }

    private void applyPendingInvalidations() {
        if (pendingInvalidations.isEmpty()) return;
        for (String namespace : Set.copyOf(pendingInvalidations)) {
            Long newVersion = execute(cmd -> cmd.incr(versionKey(namespace)), null);
            if (newVersion == null) return; // Redis sigue caido: se reintenta en la siguiente lectura
            pendingInvalidations.remove(namespace);
            recoveredInvalidations.incrementAndGet();
            log.warn("Redis disponible de nuevo: aplicada la invalidacion pendiente de '{}' (nueva version v{})", namespace, newVersion);
        }
    }

    /**
     * Inyeccion de fallo para pruebas: durante N segundos el Gateway se comporta exactamente como si
     * Redis estuviera caido. Necesario porque el Redis administrado de IBM Cloud no se puede apagar.
     * N = 0 termina la caida simulada.
     */
    public void simulateOutage(long seconds) {
        forcedDownUntil = seconds <= 0 ? 0 : System.currentTimeMillis() + seconds * 1000;
        log.warn(seconds <= 0 ? "Caida simulada de Redis TERMINADA" : "Caida simulada de Redis por {} s", seconds);
    }

    public void recordHit() { hits.incrementAndGet(); }
    public void recordMiss() { misses.incrementAndGet(); }
    public void recordBypass() { bypasses.incrementAndGet(); }

    public String status() {
        if (client == null) return "DISABLED";
        String pong = execute(RedisCommands::ping, null);
        return "PONG".equalsIgnoreCase(pong) ? "UP" : "DOWN";
    }

    public Map<String, Object> stats() {
        long h = hits.get(), m = misses.get();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("redis", status());
        s.put("simulatedOutageSecondsLeft", Math.max(0, (forcedDownUntil - System.currentTimeMillis()) / 1000));
        s.put("ttlSeconds", ttlSeconds);
        s.put("hits", h);
        s.put("misses", m);
        s.put("bypasses", bypasses.get());
        s.put("hitRatio", h + m == 0 ? 0.0 : Math.round(h * 10000.0 / (h + m)) / 100.0);
        s.put("invalidations", invalidations.get());
        s.put("lostInvalidations", lostInvalidations.get());
        s.put("recoveredInvalidations", recoveredInvalidations.get());
        s.put("pendingInvalidations", Set.copyOf(pendingInvalidations));
        s.put("redisErrors", redisErrors.get());
        s.put("lastRedisError", lastError);
        return s;
    }

    public void resetStats() {
        hits.set(0); misses.set(0); bypasses.set(0); redisErrors.set(0); invalidations.set(0);
        lostInvalidations.set(0); recoveredInvalidations.set(0);
    }

    private <T> T execute(Function<RedisCommands<String, String>, T> operation, T fallback) {
        if (client == null) {
            return fallback;
        }
        if (System.currentTimeMillis() < forcedDownUntil) {
            lastError = "Caida simulada (prueba)";
            return fallback;
        }
        if (System.currentTimeMillis() < unavailableUntil) {
            return fallback;
        }
        try {
            return operation.apply(commands());
        } catch (Exception e) {
            redisErrors.incrementAndGet();
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            unavailableUntil = System.currentTimeMillis() + cooldownMillis;
            log.warn("Redis no disponible ({}). El Gateway sigue SIN cache durante {} s", lastError, cooldownMillis / 1000);
            return fallback;
        }
    }

    private synchronized RedisCommands<String, String> commands() {
        if (connection == null || !connection.isOpen()) {
            connection = client.connect();
        }
        return connection.sync();
    }

    private String versionKey(String namespace) {
        return "gw:" + namespace + ":version";
    }

    @PreDestroy
    public void shutdown() {
        if (connection != null) connection.close();
        if (client != null) client.shutdown();
    }
}
