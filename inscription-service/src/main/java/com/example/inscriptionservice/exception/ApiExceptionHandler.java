package com.example.inscriptionservice.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(InscriptionException.class)
    public ResponseEntity<Map<String, Object>> business(InscriptionException e) {
        if (e.getErrorType() != null) com.example.inscriptionservice.datalake.DataLakeLogFilter.errorType(e.getErrorType());
        return ResponseEntity.status(e.getStatus())
            .body(Map.of("error", e.getMessage(), "codigo", e.getStatus().value()));
    }

    /** La restriccion unica de la BD rechazo una fila duplicada (p. ej. carrera entre dos peticiones). */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> duplicate(DataIntegrityViolationException e) {
        com.example.inscriptionservice.datalake.DataLakeLogFilter.errorType("YaInscrito");
        log.warn("Restriccion de integridad violada: {}", e.getMostSpecificCause().getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(Map.of("error", "El registro ya existe (restriccion unica)", "codigo", 409));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage(), "codigo", 400));
    }
}
