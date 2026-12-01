package com.example.studentservice.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Metadatos de la fotografia (lo que guarda la BD) + URL temporal firmada. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PhotoResponseDTO {
    private Long studentId;
    private String objectKey;
    private String originalName;
    private String contentType;
    private Long sizeBytes;
    private LocalDateTime uploadedAt;
    private String url;
    private long urlExpiresInSeconds;
}
