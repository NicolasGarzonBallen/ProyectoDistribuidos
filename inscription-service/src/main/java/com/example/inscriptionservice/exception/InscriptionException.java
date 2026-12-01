package com.example.inscriptionservice.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * Error de negocio con su codigo HTTP correcto (nunca 500):
 * 404 no existe la inscripcion, 409 conflicto (sin cupo / ya inscrito),
 * 422 datos que no se pueden procesar (estudiante o curso inexistente o INACTIVO),
 * 503 un modulo del que dependemos no respondio.
 */
@Getter
public class InscriptionException extends RuntimeException {
    private final HttpStatus status;
    /** Motivo de negocio para el data lake (error_type): CupoAgotado, EstudianteNoExiste, ... */
    private String errorType;

    public InscriptionException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static InscriptionException notFound(String message) { return new InscriptionException(HttpStatus.NOT_FOUND, message); }
    public static InscriptionException conflict(String message) { return new InscriptionException(HttpStatus.CONFLICT, message); }
    public static InscriptionException unprocessable(String message) { return new InscriptionException(HttpStatus.UNPROCESSABLE_ENTITY, message); }
    public static InscriptionException unavailable(String message) { return new InscriptionException(HttpStatus.SERVICE_UNAVAILABLE, message); }

    public InscriptionException withType(String type) {
        this.errorType = type;
        return this;
    }
}
