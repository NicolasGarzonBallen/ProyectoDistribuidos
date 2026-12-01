package com.example.subjectservice.controller;

import com.example.subjectservice.DTO.*;
import com.example.subjectservice.service.CourseService;
import com.example.subjectservice.service.CourseStateException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/courses")
@RequiredArgsConstructor
@Tag(name = "Course", description = "Oferta real de una materia: horario, periodo, cupo y estado. N:1 Subject, N:1 Docent")
public class CourseController {
    private final CourseService courseService;

    @GetMapping
    @Operation(summary = "Listar cursos con paginacion, ordenamiento y filtros (periodo, materia, docente, estado)")
    public ResponseEntity<PaginationResponseDTO<CourseResponseDTO>> getAll(
            @RequestParam(defaultValue = "0") int pageNumber,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(defaultValue = "id") String sortBy,
            @RequestParam(defaultValue = "ASC") String sortDirection,
            @RequestParam(required = false) String period,
            @RequestParam(required = false) Long subjectId,
            @RequestParam(required = false) Long docentId,
            @RequestParam(required = false) String status) {

        pageSize = Math.min(Math.max(pageSize, 5), 20);
        PaginationDTO pagination = new PaginationDTO(pageNumber, pageSize, sortBy, sortDirection);
        CourseFilterDTO filter = new CourseFilterDTO(period, subjectId, docentId, status);

        Page<CourseResponseDTO> page = courseService.getAll(pagination, filter);
        return ResponseEntity.ok(new PaginationResponseDTO<>(page.getContent(), page.getNumber(), page.getSize(),
            page.getTotalElements(), page.getTotalPages(), page.hasNext(), page.hasPrevious()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Obtener curso por ID (usado tambien por inscription-service y el API Gateway)")
    public ResponseEntity<?> getById(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(courseService.getById(id));
        } catch (CourseStateException e) {
            return error(e);
        }
    }

    @PostMapping
    @Operation(summary = "Crear curso (oferta de una materia con un docente, periodo y cupo). Nace ACTIVO")
    public ResponseEntity<?> create(@RequestBody CourseDTO dto) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(courseService.create(dto));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/{id}")
    @Operation(summary = "Actualizar curso")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody CourseDTO dto) {
        try {
            return ResponseEntity.ok(courseService.update(id, dto));
        } catch (CourseStateException e) {
            return error(e);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "A1: 'eliminar' un curso = marcarlo INACTIVO (UPDATE, no DELETE)",
        description = "El curso y sus inscripciones se conservan; solo deja de aceptar inscripciones nuevas (422).")
    public ResponseEntity<?> delete(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(courseService.deactivate(id));
        } catch (CourseStateException e) {
            return error(e);
        }
    }

    @PostMapping("/{id}/activate")
    @Operation(summary = "Reactivar un curso INACTIVO")
    public ResponseEntity<?> activate(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(courseService.activate(id));
        } catch (CourseStateException e) {
            return error(e);
        }
    }

    @PostMapping("/{id}/enroll")
    @Operation(summary = "A2: tomar un cupo de forma atomica (llamado por inscription-service)",
        description = "UPDATE condicional en una sola sentencia. 409 sin cupo, 422 curso INACTIVO, 404 no existe.")
    public ResponseEntity<?> enroll(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(courseService.enroll(id));
        } catch (CourseStateException e) {
            return error(e);
        }
    }

    @PostMapping("/{id}/release")
    @Operation(summary = "Liberar un cupo (cancelacion o compensacion de una inscripcion fallida). Nunca queda negativo")
    public ResponseEntity<?> release(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(courseService.release(id));
        } catch (CourseStateException e) {
            return error(e);
        }
    }

    private ResponseEntity<Map<String, String>> error(CourseStateException e) {
        if (e.getErrorType() != null) com.example.subjectservice.datalake.DataLakeLogFilter.errorType(e.getErrorType());
        return ResponseEntity.status(e.getStatus()).body(Map.of("error", e.getMessage()));
    }
}
