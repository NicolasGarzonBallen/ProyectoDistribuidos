package com.example.subjectservice.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Metadatos del PDF (lo que guarda la BD) + URL temporal firmada para descargarlo. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SubjectFileResponseDTO {
    private Long id;
    private Long subjectId;
    private String objectKey;
    private String originalName;
    private String contentType;
    private long sizeBytes;
    private LocalDateTime uploadedAt;
    private String downloadUrl;
    private long urlExpiresInSeconds;
}
