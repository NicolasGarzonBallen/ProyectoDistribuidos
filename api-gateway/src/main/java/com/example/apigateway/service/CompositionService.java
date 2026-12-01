package com.example.apigateway.service;

import com.example.apigateway.DTO.*;
import com.example.apigateway.client.RetryableGatewayClient;
import com.example.apigateway.config.ServiceUrlsConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Implementa el patron Backend for Frontend (BFF) del endpoint
 * GET /api/estudiantes/{id}/detalle, siguiendo al pie de la letra los 5 pasos
 * de la seccion 6.1 del enunciado. Cada llamada HTTP pasa por
 * RetryableGatewayClient, asi que hereda la misma tolerancia a fallos
 * (5 intentos, 5 segundos de espera) que el enrutamiento simple.
 */
@Service
@RequiredArgsConstructor
public class CompositionService {

    private final RetryableGatewayClient gatewayClient;
    private final ServiceUrlsConfig serviceUrls;

    public EstudianteDetalleResponseDTO getStudentDetail(Long studentId) {
        // Paso 1: GET Estudiante/{id} al modulo Estudiantes
        StudentRawDTO student = gatewayClient.getForObject("student-service",
            serviceUrls.getStudentServiceUrl() + "/api/students/" + studentId, StudentRawDTO.class);

        EstudianteInfoDTO estudianteInfo = new EstudianteInfoDTO(
            student.getId(), student.getName() + " " + student.getLastName(), student.getProgramName(),
            student.getPhotoUrl());

        // Paso 2: GET Inscripciones?estudianteId={id} al modulo Inscripciones
        // (ya trae, para cada inscripcion, sus Notas -- no requiere otra llamada)
        InscriptionPageRawDTO inscriptionsPage = gatewayClient.getForObject("inscription-service",
            serviceUrls.getInscriptionServiceUrl() + "/api/inscriptions?studentId=" + studentId + "&pageSize=20",
            InscriptionPageRawDTO.class);

        List<InscripcionDetalleDTO> inscripcionesDetalle = inscriptionsPage.getContent().stream()
            .map(this::enrichInscription)
            .toList();

        return new EstudianteDetalleResponseDTO(estudianteInfo, inscripcionesDetalle);
    }

    private InscripcionDetalleDTO enrichInscription(InscriptionRawDTO inscription) {
        // Paso 3: para cada inscripcion, GET Curso/{cursoId} al modulo Materias
        CourseRawDTO course = gatewayClient.getForObject("subject-service",
            serviceUrls.getSubjectServiceUrl() + "/api/courses/" + inscription.getCursoId(), CourseRawDTO.class);

        // Paso 4: para cada curso, GET Docente/{docenteId} al modulo Materias
        DocenteDTO docenteDTO;
        if (course.getDocentId() != null) {
            DocentRawDTO docent = gatewayClient.getForObject("subject-service",
                serviceUrls.getSubjectServiceUrl() + "/api/docents/" + course.getDocentId(), DocentRawDTO.class);
            docenteDTO = new DocenteDTO(docent.getId(), docent.getName());
        } else {
            docenteDTO = null;
        }

        CursoDTO cursoDTO = new CursoDTO(course.getId(), course.getName(), course.getSchedule(), docenteDTO);

        List<NotaDTO> notas = inscription.getGrades() == null ? List.of() :
            inscription.getGrades().stream().map(g -> new NotaDTO(g.getType(), g.getValue())).toList();

        // Paso 5: el Gateway ensambla todo en un solo JSON de respuesta
        return new InscripcionDetalleDTO(inscription.getId(), inscription.getPeriod(),
            inscription.getStatus(), cursoDTO, notas);
    }
}
