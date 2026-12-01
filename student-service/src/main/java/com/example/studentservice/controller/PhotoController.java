package com.example.studentservice.controller;

import com.example.studentservice.service.PhotoService;
import com.example.studentservice.storage.StorageUnavailableException;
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
@RequestMapping("/api/students/{studentId}/photo")
@RequiredArgsConstructor
@Tag(name = "Photo", description = "Fotografia del estudiante (Cloud Object Storage, bucket privado, URL firmada)")
public class PhotoController {
    private final PhotoService photoService;

    @RequestMapping(method = {RequestMethod.POST, RequestMethod.PUT}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Subir o reemplazar la fotografia (multipart/form-data, campo 'file'; JPG o PNG, max 2 MB)")
    public ResponseEntity<?> upload(@PathVariable Long studentId, @RequestParam("file") MultipartFile file) throws IOException {
        try {
            return ResponseEntity.ok(photoService.uploadPhoto(studentId, file));
        } catch (PhotoService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (PhotoService.FileTooLargeException e) {
            return error(HttpStatus.PAYLOAD_TOO_LARGE, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, e.getMessage());
        } catch (StorageUnavailableException e) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    @GetMapping
    @Operation(summary = "Metadatos de la fotografia y URL temporal firmada para verla")
    public ResponseEntity<?> get(@PathVariable Long studentId) {
        try {
            return ResponseEntity.ok(photoService.getPhoto(studentId));
        } catch (PhotoService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    private ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
