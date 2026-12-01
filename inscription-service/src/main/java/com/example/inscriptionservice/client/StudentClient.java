package com.example.inscriptionservice.client;

import com.example.inscriptionservice.DTO.StudentDTO;
import com.example.inscriptionservice.exception.InscriptionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Cliente hacia student-service. Traduce cada situacion a su codigo correcto:
 * el estudiante no existe -> 422; student-service no responde -> 503 (nunca 500).
 */
@Component
public class StudentClient {
    private final RestTemplate restTemplate;
    private final String studentServiceUrl;

    public StudentClient(RestTemplate restTemplate, @Value("${services.student.url}") String studentServiceUrl) {
        this.restTemplate = restTemplate;
        this.studentServiceUrl = studentServiceUrl;
    }

    public StudentDTO getStudentById(Long id) {
        try {
            return restTemplate.getForObject(studentServiceUrl + "/api/students/" + id, StudentDTO.class);
        } catch (HttpClientErrorException.NotFound e) {
            throw InscriptionException.unprocessable("No existe el estudiante con id " + id).withType("EstudianteNoExiste");
        } catch (RestClientException e) {
            throw InscriptionException.unavailable("student-service no esta disponible: " + e.getMessage()).withType("EstudiantesNoDisponible");
        }
    }
}
