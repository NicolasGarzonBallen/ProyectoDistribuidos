package com.example.inscriptionservice.controller;

import com.example.inscriptionservice.DTO.*;
import com.example.inscriptionservice.service.InscriptionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/inscriptions")
@RequiredArgsConstructor
@Tag(name = "Inscription", description = "Entidad raiz. studentId/cursoId son ids externos, sin FK real")
public class InscriptionController {
    private final InscriptionService inscriptionService;

    @GetMapping
    @Operation(summary = "Listar inscripciones con paginacion, ordenamiento y filtros (estudiante, curso, estado, periodo)")
    public ResponseEntity<PaginationResponseDTO<InscriptionResponseDTO>> getAll(
            @RequestParam(defaultValue = "0") int pageNumber,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(defaultValue = "id") String sortBy,
            @RequestParam(defaultValue = "ASC") String sortDirection,
            @RequestParam(required = false) Long studentId,
            @RequestParam(required = false) Long cursoId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String period) {

        pageSize = Math.min(Math.max(pageSize, 5), 20);
        PaginationDTO pagination = new PaginationDTO(pageNumber, pageSize, sortBy, sortDirection);
        InscriptionFilterDTO filter = new InscriptionFilterDTO(studentId, cursoId, status, period);

        Page<InscriptionResponseDTO> page = inscriptionService.getAll(pagination, filter);
        return ResponseEntity.ok(new PaginationResponseDTO<>(page.getContent(), page.getNumber(), page.getSize(),
            page.getTotalElements(), page.getTotalPages(), page.hasNext(), page.hasPrevious()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Obtener inscripcion por ID, con notas incluidas (usado tambien por el API Gateway en /detalle)")
    public ResponseEntity<InscriptionResponseDTO> getById(@PathVariable Long id) {
        return ResponseEntity.ok(inscriptionService.getById(id));
    }

    @PostMapping
    @Operation(summary = "A2: crear inscripcion (cupo atomico, sin duplicados, idempotente)",
        description = """
            Encabezado opcional Idempotency-Key: si se repite, devuelve la inscripcion ya creada (cabecera
            Idempotent-Replayed: true) y NO crea otra ni toma otro cupo.
            Respuestas: 201 creada | 409 sin cupo o ya inscrito | 422 estudiante/curso inexistente o INACTIVO |
            503 student-service o subject-service no responde. Nunca 500.""")
    public ResponseEntity<InscriptionResponseDTO> create(
            @RequestBody InscriptionDTO dto,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        var result = inscriptionService.create(dto, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED)
            .header("Idempotent-Replayed", String.valueOf(result.replayed()))
            .body(result.inscription());
    }

    @PutMapping("/{id}")
    @Operation(summary = "Reemplazar una inscripcion")
    public ResponseEntity<InscriptionResponseDTO> update(@PathVariable Long id, @RequestBody InscriptionDTO dto) {
        return ResponseEntity.ok(inscriptionService.update(id, dto));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Actualizar parcialmente una inscripcion")
    public ResponseEntity<InscriptionResponseDTO> patch(@PathVariable Long id, @RequestBody InscriptionDTO dto) {
        return ResponseEntity.ok(inscriptionService.update(id, dto));
    }

    @PatchMapping("/{id}/status")
    @Operation(summary = "Cambiar el estado (activa/completada/cancelada). Cancelar libera el cupo; reactivar lo toma de forma atomica (409 si no hay)")
    public ResponseEntity<InscriptionResponseDTO> changeStatus(@PathVariable Long id, @RequestBody RecordStatusDTO dto) {
        return ResponseEntity.ok(inscriptionService.changeStatus(id, dto));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "A1: 'eliminar' una inscripcion = cancelarla (conserva notas e historial y libera el cupo)")
    public ResponseEntity<InscriptionResponseDTO> delete(@PathVariable Long id) {
        return ResponseEntity.ok(inscriptionService.delete(id));
    }
}
