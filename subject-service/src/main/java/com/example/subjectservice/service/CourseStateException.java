package com.example.subjectservice.service;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/** Errores de negocio de un curso con su codigo HTTP: 404 no existe, 409 sin cupo, 422 inactivo. */
@Getter
public class CourseStateException extends RuntimeException {
    private final HttpStatus status;
    private String errorType;

    public CourseStateException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static CourseStateException notFound(Long id) {
        CourseStateException e = new CourseStateException(HttpStatus.NOT_FOUND, "Curso no encontrado con id: " + id);
        e.errorType = "CursoNoExiste";
        return e;
    }

    public static CourseStateException inactive(Long id) {
        CourseStateException e = new CourseStateException(HttpStatus.UNPROCESSABLE_ENTITY, "El curso " + id + " esta INACTIVO");
        e.errorType = "CursoInactivo";
        return e;
    }

    public static CourseStateException noSeats(Long id) {
        CourseStateException e = new CourseStateException(HttpStatus.CONFLICT, "El curso " + id + " ya no tiene cupos disponibles");
        e.errorType = "CupoAgotado";
        return e;
    }

    public String getErrorType() {
        return errorType;
    }
}
