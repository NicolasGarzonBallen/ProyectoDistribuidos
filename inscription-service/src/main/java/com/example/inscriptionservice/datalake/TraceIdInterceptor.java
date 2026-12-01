package com.example.inscriptionservice.datalake;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Reenvia el trace_id de la peticion en curso en el encabezado x-trace-id en CADA llamada a otro
 * modulo. Sin esto cada modulo inventaria su propio id y no se podria reconstruir el recorrido.
 */
public class TraceIdInterceptor implements ClientHttpRequestInterceptor {
    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        String trace = DataLakeLogFilter.currentTraceId();
        if (trace != null) request.getHeaders().set(DataLakeLogFilter.TRACE_HEADER, trace);
        return execution.execute(request, body);
    }
}
