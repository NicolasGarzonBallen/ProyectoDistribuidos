package com.example.inscriptionservice.service;

import com.example.inscriptionservice.DTO.*;
import com.example.inscriptionservice.client.StudentClient;
import com.example.inscriptionservice.client.SubjectClient;
import com.example.inscriptionservice.management.GradeRepository;
import com.example.inscriptionservice.management.InscriptionRepository;
import com.example.inscriptionservice.management.InscriptionSpecification;
import com.example.inscriptionservice.management.RecordStatusRepository;
import com.example.inscriptionservice.model.Inscription;
import com.example.inscriptionservice.model.RecordStatus;
import com.example.inscriptionservice.exception.InscriptionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class InscriptionService {
    private final InscriptionRepository inscriptionRepository;
    private final GradeRepository gradeRepository;
    private final RecordStatusRepository recordStatusRepository;
    private final StudentClient studentClient;
    private final SubjectClient subjectClient;
    private final InscriptionWriter writer;

    public Page<InscriptionResponseDTO> getAll(PaginationDTO pagination, InscriptionFilterDTO filter) {
        Sort.Direction direction;
        try {
            direction = Sort.Direction.valueOf(pagination.getSortDirection().toUpperCase());
        } catch (Exception e) {
            direction = Sort.Direction.ASC;
        }
        Pageable pageable = PageRequest.of(pagination.getPageNumber(), pagination.getPageSize(),
            Sort.by(direction, pagination.getSortBy()));

        return inscriptionRepository.findAll(InscriptionSpecification.filter(filter), pageable)
            .map(this::toResponseDTOLight);
    }

    public InscriptionResponseDTO getById(Long id) {
        Inscription inscription = inscriptionRepository.findById(id)
            .orElseThrow(() -> InscriptionException.notFound("Inscripcion no encontrada con id: " + id));
        return toResponseDTOFull(inscription);
    }

    /** Resultado de crear: la inscripcion y si fue una repeticion de una Idempotency-Key ya usada. */
    public record CreateResult(InscriptionResponseDTO inscription, boolean replayed) { }

    /**
     * A2 - Crear una inscripcion de forma consistente sin FK entre bases:
     *  1. Idempotencia: si la Idempotency-Key ya creo una inscripcion, se devuelve esa (no se crea otra).
     *  2. Validar estudiante y curso por HTTP: inexistente o INACTIVO -> 422; modulo caido -> 503.
     *  3. Restriccion unica (estudiante, curso): ya inscrito -> 409.
     *  4. Tomar el cupo con un UPDATE condicional atomico en subject-service: sin cupo -> 409.
     *  5. Guardar en una transaccion propia. Si la BD la rechaza (dos peticiones simultaneas con el mismo
     *     estudiante/curso o la misma clave), se COMPENSA devolviendo el cupo tomado en el paso 4.
     * El cupo (base de Materias) y la inscripcion (base de Inscripciones) estan en bases distintas, asi que
     * no pueden ir en una sola transaccion: el paso 5 es la compensacion que mantiene el cupo correcto.
     */
    public CreateResult create(InscriptionDTO dto, String idempotencyKey) {
        if (dto.getStudentId() == null || dto.getCursoId() == null) {
            throw new IllegalArgumentException("studentId y cursoId son obligatorios");
        }
        String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();
        if (key != null && key.length() > 100) {
            throw new IllegalArgumentException("Idempotency-Key admite maximo 100 caracteres");
        }

        // 1. Repeticion de la misma solicitud
        if (key != null) {
            var previous = inscriptionRepository.findByIdempotencyKey(key);
            if (previous.isPresent()) {
                return new CreateResult(replay(previous.get(), dto), true);
            }
        }

        // 2. Validar al escribir (los otros modulos son los duenos de esos datos)
        var student = studentClient.getStudentById(dto.getStudentId());
        if ("INACTIVO".equalsIgnoreCase(student.getStatus())) {
            throw InscriptionException.unprocessable("El estudiante " + dto.getStudentId() + " esta INACTIVO").withType("EstudianteInactivo");
        }
        var course = subjectClient.getCourseById(dto.getCursoId());
        if ("INACTIVO".equalsIgnoreCase(course.getStatus())) {
            throw InscriptionException.unprocessable("El curso " + dto.getCursoId() + " esta INACTIVO").withType("CursoInactivo");
        }

        // 3. No hay doble inscripcion (la restriccion unica de la BD es la garantia final)
        if (inscriptionRepository.findByStudentIdAndCursoId(dto.getStudentId(), dto.getCursoId()).isPresent()) {
            throw InscriptionException.conflict("El estudiante " + dto.getStudentId() + " ya tiene una inscripcion en el curso "
                + dto.getCursoId() + " (si estaba cancelada, reactivela con PATCH /status)").withType("YaInscrito");
        }

        // 4. Tomar el cupo de forma atomica (409 sin cupo, 422 curso inactivo, 503 modulo caido)
        subjectClient.enrollInCourse(dto.getCursoId());

        // 5. Guardar; si la BD rechaza la fila, compensar
        Inscription saved;
        try {
            saved = writer.insert(dto.getStudentId(), dto.getCursoId(), dto.getPeriod(), key);
        } catch (DataIntegrityViolationException e) {
            subjectClient.releaseFromCourse(dto.getCursoId());
            log.warn("Inscripcion rechazada por restriccion unica (estudiante {}, curso {}); cupo devuelto",
                dto.getStudentId(), dto.getCursoId());
            if (key != null) {
                var winner = inscriptionRepository.findByIdempotencyKey(key);
                if (winner.isPresent()) {
                    return new CreateResult(replay(winner.get(), dto), true);
                }
            }
            throw InscriptionException.conflict("El estudiante " + dto.getStudentId() + " ya esta inscrito en el curso " + dto.getCursoId()).withType("YaInscrito");
        } catch (RuntimeException e) {
            subjectClient.releaseFromCourse(dto.getCursoId());
            log.error("No se pudo guardar la inscripcion; cupo devuelto: {}", e.getMessage());
            throw InscriptionException.unavailable("No se pudo guardar la inscripcion").withType("ErrorAlGuardar");
        }

        log.info("Inscripcion {} creada (estudiante {}, curso {}, clave {})", saved.getId(), dto.getStudentId(), dto.getCursoId(), key);
        InscriptionResponseDTO response = toResponseDTOLight(saved);
        response.setStudentName(student.getName() + " " + student.getLastName());
        response.setCourseName(course.getName());
        return new CreateResult(response, false);
    }

    /** Una clave repetida debe venir con los mismos datos; si no, es un error del cliente. */
    private InscriptionResponseDTO replay(Inscription previous, InscriptionDTO dto) {
        if (!previous.getStudentId().equals(dto.getStudentId()) || !previous.getCursoId().equals(dto.getCursoId())) {
            throw InscriptionException.unprocessable("La Idempotency-Key ya se uso para otra inscripcion distinta").withType("IdempotencyKeyReutilizada");
        }
        log.info("Idempotency-Key repetida: se devuelve la inscripcion {} sin crear otra", previous.getId());
        return toResponseDTOLight(previous);
    }

    @Transactional
    public InscriptionResponseDTO update(Long id, InscriptionDTO dto) {
        Inscription inscription = inscriptionRepository.findById(id)
            .orElseThrow(() -> InscriptionException.notFound("Inscripcion no encontrada con id: " + id));

        Long studentId = dto.getStudentId() != null ? dto.getStudentId() : inscription.getStudentId();
        Long cursoId = dto.getCursoId() != null ? dto.getCursoId() : inscription.getCursoId();
        String status = dto.getStatus() != null ? dto.getStatus() : inscription.getStatus();
        validateStatus(status);

        var student = studentClient.getStudentById(studentId);
        var course = subjectClient.getCourseById(cursoId);
        boolean courseChanged = !cursoId.equals(inscription.getCursoId());
        boolean wasActive = "activa".equalsIgnoreCase(inscription.getStatus());
        boolean willBeActive = "activa".equalsIgnoreCase(status);

        if (willBeActive) {
            var existing = inscriptionRepository.findByStudentIdAndCursoIdAndStatus(studentId, cursoId, "activa");
            if (existing.isPresent() && !existing.get().getId().equals(id)) {
                throw InscriptionException.conflict("El estudiante ya tiene una inscripcion activa en este curso").withType("YaInscrito");
            }
        }
        if (wasActive && (!willBeActive || courseChanged)) {
            subjectClient.releaseFromCourse(inscription.getCursoId());
        }
        if (willBeActive && (!wasActive || courseChanged)) {
            subjectClient.enrollInCourse(cursoId);
        }

        String previousStatus = inscription.getStatus();
        inscription.setStudentId(studentId);
        inscription.setCursoId(cursoId);
        inscription.setPeriod(dto.getPeriod() != null ? dto.getPeriod() : inscription.getPeriod());
        inscription.setStatus(status);
        Inscription saved = inscriptionRepository.save(inscription);

        if (!status.equalsIgnoreCase(previousStatus)) {
            RecordStatus history = new RecordStatus();
            history.setPreviousStatus(previousStatus);
            history.setNewStatus(status);
            history.setReason("Inscripcion actualizada");
            history.setInscription(saved);
            recordStatusRepository.save(history);
        }

        InscriptionResponseDTO response = toResponseDTOFull(saved);
        response.setStudentName(student.getName() + " " + student.getLastName());
        response.setCourseName(course.getName());
        return response;
    }

    @Transactional
    public InscriptionResponseDTO changeStatus(Long id, RecordStatusDTO dto) {
        Inscription inscription = inscriptionRepository.findById(id)
            .orElseThrow(() -> InscriptionException.notFound("Inscripcion no encontrada con id: " + id));

        validateStatus(dto.getNewStatus());
        String previous = inscription.getStatus();
        inscription.setStatus(dto.getNewStatus());
        inscriptionRepository.save(inscription);

        RecordStatus history = new RecordStatus();
        history.setPreviousStatus(previous);
        history.setNewStatus(dto.getNewStatus());
        history.setReason(dto.getReason());
        history.setInscription(inscription);
        recordStatusRepository.save(history);

        // Mantiene el cupo sincronizado al cambiar entre estados activos e inactivos.
        if ("cancelada".equalsIgnoreCase(dto.getNewStatus()) && !"cancelada".equalsIgnoreCase(previous)) {
            subjectClient.releaseFromCourse(inscription.getCursoId());
        } else if ("activa".equalsIgnoreCase(dto.getNewStatus()) && !"activa".equalsIgnoreCase(previous)) {
            subjectClient.enrollInCourse(inscription.getCursoId());
        }

        return toResponseDTOFull(inscription);
    }

    /**
     * A1 aplicado tambien aqui: una inscripcion no se borra, se CANCELA (conserva notas e historial)
     * y se libera su cupo. Repetir la operacion no libera otro cupo.
     */
    @Transactional
    public InscriptionResponseDTO delete(Long id) {
        Inscription inscription = inscriptionRepository.findById(id)
            .orElseThrow(() -> InscriptionException.notFound("Inscripcion no encontrada con id: " + id));
        if ("cancelada".equalsIgnoreCase(inscription.getStatus())) {
            return toResponseDTOLight(inscription);
        }
        return changeStatus(id, new RecordStatusDTO("cancelada", "Inscripcion eliminada (cancelada)"));
    }

    private void validateStatus(String status) {
        if (status == null || !("activa".equalsIgnoreCase(status)
                || "completada".equalsIgnoreCase(status)
                || "cancelada".equalsIgnoreCase(status))) {
            throw new IllegalArgumentException("Estado invalido. Use activa, completada o cancelada");
        }
    }

    // Version liviana para listados (evita 2N llamadas HTTP al paginar)
    private InscriptionResponseDTO toResponseDTOLight(Inscription inscription) {
        InscriptionResponseDTO dto = new InscriptionResponseDTO();
        dto.setId(inscription.getId());
        dto.setStudentId(inscription.getStudentId());
        dto.setCursoId(inscription.getCursoId());
        dto.setPeriod(inscription.getPeriod());
        dto.setStatus(inscription.getStatus());
        dto.setInscriptionDate(inscription.getInscriptionDate());
        dto.setGrades(gradeRepository.findByInscriptionId(inscription.getId()).stream()
            .map(g -> new GradeResponseDTO(g.getId(), g.getType(), g.getValue())).toList());
        return dto;
    }

    // Version completa para lectura individual: si trae nombre de estudiante/curso
    private InscriptionResponseDTO toResponseDTOFull(Inscription inscription) {
        InscriptionResponseDTO dto = toResponseDTOLight(inscription);
        try {
            var student = studentClient.getStudentById(inscription.getStudentId());
            dto.setStudentName(student.getName() + " " + student.getLastName());
        } catch (RuntimeException ignored) { }
        try {
            var course = subjectClient.getCourseById(inscription.getCursoId());
            dto.setCourseName(course.getName());
        } catch (RuntimeException ignored) { }
        return dto;
    }
}
