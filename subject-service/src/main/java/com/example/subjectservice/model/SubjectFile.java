package com.example.subjectservice.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * PDF con el contenido tematico de una materia. N archivos : 1 Subject (FK real,
 * misma base subjects_db). El PDF vive en Cloud Object Storage; aqui solo se
 * guardan sus METADATOS: clave del objeto, nombre original, tipo y tamano.
 */
@Entity
@Table(name = "subject_files")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SubjectFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "subject_id", nullable = false)
    private Subject subject;

    @Column(name = "object_key", nullable = false, unique = true)
    private String objectKey;

    @Column(name = "original_name", nullable = false)
    private String originalName;

    @Column(name = "content_type", nullable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "uploaded_at", nullable = false)
    private LocalDateTime uploadedAt;
}
