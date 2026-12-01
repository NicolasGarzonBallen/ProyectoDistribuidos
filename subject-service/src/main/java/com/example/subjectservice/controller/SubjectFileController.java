package com.example.subjectservice.controller;

import com.example.subjectservice.service.SubjectFileService;
import com.example.subjectservice.storage.StorageUnavailableException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/subjects/{subjectId}/files")
@RequiredArgsConstructor
@Tag(name = "Subject files", description = "PDFs del contenido tematico de una materia (bucket privado, URL firmada)")
public class SubjectFileController {
    private final SubjectFileService fileService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Subir un PDF a la materia (multipart/form-data, campo 'file'; max 10 MB)")
    public ResponseEntity<?> upload(@PathVariable Long subjectId, @RequestParam("file") MultipartFile file) throws IOException {
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(fileService.upload(subjectId, file));
        } catch (SubjectFileService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (SubjectFileService.FileTooLargeException e) {
            return error(HttpStatus.PAYLOAD_TOO_LARGE, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, e.getMessage());
        } catch (StorageUnavailableException e) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    @GetMapping
    @Operation(summary = "Listar los PDFs de la materia, cada uno con su URL temporal de descarga")
    public ResponseEntity<?> list(@PathVariable Long subjectId) {
        try {
            return ResponseEntity.ok(fileService.list(subjectId));
        } catch (SubjectFileService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @GetMapping("/{fileId}")
    @Operation(summary = "Metadatos de un PDF y una URL temporal nueva para descargarlo")
    public ResponseEntity<?> get(@PathVariable Long subjectId, @PathVariable Long fileId) {
        try {
            return ResponseEntity.ok(fileService.get(subjectId, fileId));
        } catch (SubjectFileService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @DeleteMapping("/{fileId}")
    @Operation(summary = "Eliminar un PDF (borra el objeto del bucket y sus metadatos)")
    public ResponseEntity<?> delete(@PathVariable Long subjectId, @PathVariable Long fileId) {
        try {
            fileService.delete(subjectId, fileId);
            return ResponseEntity.noContent().build();
        } catch (SubjectFileService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    private ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
