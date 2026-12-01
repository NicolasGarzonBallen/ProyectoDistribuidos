package com.example.inscriptionservice.client;

import com.example.inscriptionservice.DTO.CourseDTO;
import com.example.inscriptionservice.exception.InscriptionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Cliente hacia subject-service. El cupo vive en la base de Materias (es su dueno):
 * tomarlo es un UPDATE condicional atomico alla (POST /api/courses/{id}/enroll).
 */
@Slf4j
@Component
public class SubjectClient {
    private final RestTemplate restTemplate;
    private final String subjectServiceUrl;

    public SubjectClient(RestTemplate restTemplate, @Value("${services.subject.url}") String subjectServiceUrl) {
        this.restTemplate = restTemplate;
        this.subjectServiceUrl = subjectServiceUrl;
    }

    public CourseDTO getCourseById(Long id) {
        try {
            return restTemplate.getForObject(subjectServiceUrl + "/api/courses/" + id, CourseDTO.class);
        } catch (HttpClientErrorException.NotFound e) {
            throw InscriptionException.unprocessable("No existe el curso con id " + id).withType("CursoNoExiste");
        } catch (RestClientException e) {
            throw InscriptionException.unavailable("subject-service no esta disponible: " + e.getMessage()).withType("MateriasNoDisponible");
        }
    }

    /** Toma un cupo de forma atomica. 409 si no hay cupo, 422 si el curso esta INACTIVO o no existe. */
    public void enrollInCourse(Long courseId) {
        try {
            restTemplate.postForObject(subjectServiceUrl + "/api/courses/" + courseId + "/enroll", null, CourseDTO.class);
        } catch (HttpClientErrorException.Conflict e) {
            throw InscriptionException.conflict("El curso " + courseId + " ya no tiene cupos disponibles").withType("CupoAgotado");
        } catch (HttpClientErrorException.UnprocessableEntity e) {
            throw InscriptionException.unprocessable("El curso " + courseId + " esta INACTIVO").withType("CursoInactivo");
        } catch (HttpClientErrorException.NotFound e) {
            throw InscriptionException.unprocessable("No existe el curso con id " + courseId).withType("CursoNoExiste");
        } catch (RestClientException e) {
            throw InscriptionException.unavailable("subject-service no esta disponible: " + e.getMessage()).withType("MateriasNoDisponible");
        }
    }

    /**
     * Libera un cupo (cancelacion, o compensacion cuando la inscripcion no se pudo guardar).
     * Si falla no se bloquea la operacion: queda en el log para reconciliar.
     */
    public void releaseFromCourse(Long courseId) {
        try {
            restTemplate.postForObject(subjectServiceUrl + "/api/courses/" + courseId + "/release", null, CourseDTO.class);
        } catch (RestClientException e) {
            log.error("RECONCILIAR: no se pudo liberar un cupo del curso {} ({})", courseId, e.getMessage());
        }
    }
}
