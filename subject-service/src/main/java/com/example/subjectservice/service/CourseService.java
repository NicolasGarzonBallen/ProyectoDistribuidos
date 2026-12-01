package com.example.subjectservice.service;

import com.example.subjectservice.DTO.*;
import com.example.subjectservice.management.CourseRepository;
import com.example.subjectservice.management.CourseSpecification;
import com.example.subjectservice.management.DocentRepository;
import com.example.subjectservice.management.SubjectRepository;
import com.example.subjectservice.model.Course;
import com.example.subjectservice.model.Docent;
import com.example.subjectservice.model.Subject;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CourseService {
    private final CourseRepository courseRepository;
    private final SubjectRepository subjectRepository;
    private final DocentRepository docentRepository;

    public Page<CourseResponseDTO> getAll(PaginationDTO pagination, CourseFilterDTO filter) {
        Sort.Direction direction;
        try {
            direction = Sort.Direction.valueOf(pagination.getSortDirection().toUpperCase());
        } catch (Exception e) {
            direction = Sort.Direction.ASC;
        }
        Pageable pageable = PageRequest.of(pagination.getPageNumber(), pagination.getPageSize(),
            Sort.by(direction, pagination.getSortBy()));

        if (filter != null && (filter.getPeriod() != null || filter.getSubjectId() != null
                || filter.getDocentId() != null || filter.getStatus() != null)) {
            return courseRepository.findAll(CourseSpecification.filter(filter), pageable)
                .map(this::toResponseDTO);
        }
        return courseRepository.findAll(pageable).map(this::toResponseDTO);
    }

    public CourseResponseDTO getById(Long id) {
        Course course = courseRepository.findById(id)
            .orElseThrow(() -> CourseStateException.notFound(id));
        return toResponseDTO(course);
    }

    @Transactional
    public CourseResponseDTO create(CourseDTO dto) {
        Subject subject = subjectRepository.findById(dto.getSubjectId())
            .orElseThrow(() -> new RuntimeException("Materia no encontrada con id: " + dto.getSubjectId()));
        Docent docent = docentRepository.findById(dto.getDocentId())
            .orElseThrow(() -> new RuntimeException("Docente no encontrado con id: " + dto.getDocentId()));

        Course course = new Course();
        course.setName(dto.getName());
        course.setPeriod(dto.getPeriod());
        course.setSchedule(dto.getSchedule());
        course.setCapacity(dto.getCapacity());
        course.setEnrolledCount(0);
        course.setStatus(Course.ACTIVO);
        course.setSubject(subject);
        course.setDocent(docent);
        return toResponseDTO(courseRepository.save(course));
    }

    @Transactional
    public CourseResponseDTO update(Long id, CourseDTO dto) {
        Course course = courseRepository.findById(id)
            .orElseThrow(() -> CourseStateException.notFound(id));

        if (dto.getCapacity() < course.getEnrolledCount()) {
            throw new RuntimeException("La nueva capacidad no puede ser menor a los cupos ya tomados (" +
                course.getEnrolledCount() + ")");
        }

        Subject subject = subjectRepository.findById(dto.getSubjectId())
            .orElseThrow(() -> new RuntimeException("Materia no encontrada con id: " + dto.getSubjectId()));
        Docent docent = docentRepository.findById(dto.getDocentId())
            .orElseThrow(() -> new RuntimeException("Docente no encontrado con id: " + dto.getDocentId()));

        course.setName(dto.getName());
        course.setPeriod(dto.getPeriod());
        course.setSchedule(dto.getSchedule());
        course.setCapacity(dto.getCapacity());
        course.setSubject(subject);
        course.setDocent(docent);
        return toResponseDTO(courseRepository.save(course));
    }

    /**
     * A1 - "Borrar" un curso = desactivarlo (UPDATE, nunca DELETE). Sus inscripciones,
     * que viven en otra base sin FK, siguen apuntando a un curso que existe: nada queda huerfano.
     * Un curso INACTIVO ya no acepta inscripciones nuevas (422).
     */
    @Transactional
    public CourseResponseDTO deactivate(Long id) {
        Course course = courseRepository.findById(id).orElseThrow(() -> CourseStateException.notFound(id));
        course.setStatus(Course.INACTIVO);
        return toResponseDTO(courseRepository.save(course));
    }

    @Transactional
    public CourseResponseDTO activate(Long id) {
        Course course = courseRepository.findById(id).orElseThrow(() -> CourseStateException.notFound(id));
        course.setStatus(Course.ACTIVO);
        return toResponseDTO(courseRepository.save(course));
    }

    /**
     * A2 - Llamado por inscription-service al crear una inscripcion. El cupo se comprueba y
     * se descuenta en UNA sentencia condicional (ver CourseRepository.tryTakeSeat): funciona
     * aunque haya varias instancias de este servicio, porque quien serializa es la base de datos.
     * Si no se afecto ninguna fila se averigua el motivo para responder el codigo correcto.
     */
    @Transactional
    public CourseResponseDTO enroll(Long courseId) {
        if (courseRepository.tryTakeSeat(courseId) == 1) {
            return toResponseDTO(courseRepository.findById(courseId).orElseThrow());
        }
        Course course = courseRepository.findById(courseId).orElseThrow(() -> CourseStateException.notFound(courseId));
        if (!course.isActive()) {
            throw CourseStateException.inactive(courseId);
        }
        throw CourseStateException.noSeats(courseId);
    }

    /** Llamado por inscription-service al cancelar una inscripcion (o para compensar una fallida). */
    @Transactional
    public CourseResponseDTO release(Long courseId) {
        courseRepository.releaseSeat(courseId);
        return toResponseDTO(courseRepository.findById(courseId).orElseThrow(() -> CourseStateException.notFound(courseId)));
    }

    private CourseResponseDTO toResponseDTO(Course course) {
        CourseResponseDTO dto = new CourseResponseDTO();
        dto.setId(course.getId());
        dto.setName(course.getName());
        dto.setPeriod(course.getPeriod());
        dto.setSchedule(course.getSchedule());
        dto.setCapacity(course.getCapacity());
        dto.setEnrolledCount(course.getEnrolledCount());
        dto.setAvailableSlots(course.getCapacity() - course.getEnrolledCount());
        dto.setStatus(course.isActive() ? Course.ACTIVO : Course.INACTIVO);
        dto.setSubjectId(course.getSubject().getId());
        dto.setSubjectName(course.getSubject().getName());
        dto.setDocentId(course.getDocent().getId());
        dto.setDocentName(course.getDocent().getName());
        return dto;
    }
}
