package com.example.inscriptionservice.datalake;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lleva las lineas del middleware al recolector del data lake (POST /ingest, JSON Lines) en lotes,
 * desde un hilo aparte: la peticion del usuario nunca espera por el data lake.
 *
 * En Code Engine las apps no comparten disco; por eso cada modulo envia sus lineas al recolector, que
 * las guarda en su carpeta raw/ local (que nunca se sube) y las convierte en Parquet limpio.
 * Si el recolector no responde, el lote se reintenta; si el buffer se llena, se descartan las lineas
 * mas viejas y se cuentan. Sin DATALAKE_COLLECTOR_URL solo queda la salida estandar.
 */
@Slf4j
@Component
public class DataLakeShipper {

    private final String url;
    private final String token;
    private final ObjectMapper mapper;
    private final LinkedBlockingQueue<Map<String, Object>> queue = new LinkedBlockingQueue<>(20_000);
    private final List<Map<String, Object>> retry = new ArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ScheduledExecutorService worker;
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();

    public DataLakeShipper(@Value("${datalake.collector-url:}") String url,
                           @Value("${datalake.ingest-token:}") String token,
                           ObjectMapper mapper) {
        this.url = url == null ? "" : url.replaceAll("/$", "");
        this.token = token;
        this.mapper = mapper;
        this.worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "datalake-shipper");
            t.setDaemon(true);
            return t;
        });
        if (this.url.isEmpty()) {
            log.warn("DATALAKE_COLLECTOR_URL vacio: las lineas del data lake solo van a la salida estandar");
        } else {
            worker.scheduleWithFixedDelay(this::send, 2, 2, TimeUnit.SECONDS);
        }
    }

    public void ship(Map<String, Object> line) {
        if (url.isEmpty()) return;
        while (!queue.offer(line)) {
            if (queue.poll() != null) dropped.incrementAndGet();
        }
    }

    private synchronized void send() {
        List<Map<String, Object>> batch = new ArrayList<>(retry);
        retry.clear();
        queue.drainTo(batch, 2000 - batch.size());
        if (batch.isEmpty()) return;
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream(batch.size() * 400);
            for (Map<String, Object> l : batch) {
                body.write(mapper.writeValueAsBytes(l));
                body.write('\n');
            }
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url + "/ingest"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-ndjson")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
            if (token != null && !token.isBlank()) req.header("X-Ingest-Token", token);
            HttpResponse<Void> r = http.send(req.build(), HttpResponse.BodyHandlers.discarding());
            if (r.statusCode() >= 300) throw new IllegalStateException("recolector respondio " + r.statusCode());
            sent.addAndGet(batch.size());
        } catch (Exception e) {
            retry.addAll(batch);
            while (retry.size() > 20_000) {
                retry.remove(0);
                dropped.incrementAndGet();
            }
            log.debug("Data lake: recolector no disponible ({}); {} lineas en espera", e.getMessage(), retry.size());
        }
    }

    public long getSent() { return sent.get(); }
    public long getDropped() { return dropped.get(); }

    @PreDestroy
    public void shutdown() {
        worker.shutdown();
        if (!url.isEmpty()) send();   // al apagarse (nueva revision) se intenta vaciar el buffer
    }
}
