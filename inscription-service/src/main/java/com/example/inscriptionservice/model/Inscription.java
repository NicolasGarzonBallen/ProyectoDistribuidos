package com.example.inscriptionservice.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Entidad raiz del modulo. estudianteId y cursoId son ids externos (student-service
 * y subject-service respectivamente) -- nunca una FK real, porque viven en otra
 * base de datos. Grade y RecordStatus si son relaciones reales (1:N), porque
 * viven en esta misma base de datos (inscriptions_db).
 */
@Entity
// A2: un estudiante no puede tener dos inscripciones al mismo curso (restriccion unica en la BD,
// que gana incluso con peticiones simultaneas) y una Idempotency-Key solo puede crear una inscripcion.
@Table(name = "inscriptions", uniqueConstraints = {
    @UniqueConstraint(name = "uq_insc", columnNames = {"student_id", "curso_id"}),
    @UniqueConstraint(name = "uq_insc_idempotency_key", columnNames = {"idempotency_key"})
})
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Inscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "student_id", nullable = false)
    private Long studentId;

    @Column(name = "curso_id", nullable = false)
    private Long cursoId;

    @Column(name = "period")
    private String period;

    @Column(name = "status", nullable = false)
    private String status; // activa, completada, cancelada

    // Clave enviada por el cliente en el encabezado Idempotency-Key (null si no la envio).
    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "inscription_date")
    private LocalDateTime inscriptionDate;

    @OneToMany(mappedBy = "inscription", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Grade> grades = new ArrayList<>();

    @OneToMany(mappedBy = "inscription", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<RecordStatus> statusHistory = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        if (inscriptionDate == null) inscriptionDate = LocalDateTime.now();
        if (status == null) status = "activa";
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
