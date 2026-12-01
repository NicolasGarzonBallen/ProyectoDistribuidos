package com.example.subjectservice.service;

import com.example.subjectservice.DTO.SubjectFileResponseDTO;
import com.example.subjectservice.management.SubjectFileRepository;
import com.example.subjectservice.management.SubjectRepository;
import com.example.subjectservice.model.Subject;
import com.example.subjectservice.model.SubjectFile;
import com.example.subjectservice.storage.ObjectStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** PDFs con el contenido tematico de cada materia. Solo PDF, maximo 10 MB por archivo. */
@Service
@RequiredArgsConstructor
public class SubjectFileService {

    public static final long MAX_PDF_BYTES = 10L * 1024 * 1024;

    private final SubjectRepository subjectRepository;
    private final SubjectFileRepository fileRepository;
    private final ObjectStorageService storageService;

    @Transactional
    public SubjectFileResponseDTO upload(Long subjectId, MultipartFile file) throws IOException {
        Subject subject = subjectRepository.findById(subjectId)
            .orElseThrow(() -> new NotFoundException("Materia no encontrada con id: " + subjectId));

        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Debe enviar un archivo en el campo 'file'");
        }
        if (file.getSize() > MAX_PDF_BYTES) {
            throw new FileTooLargeException("El PDF supera el maximo de 10 MB");
        }
        byte[] bytes = file.getBytes();
        // Firma real de un PDF: empieza por "%PDF"
        if (bytes.length < 4 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
            throw new IllegalArgumentException("Solo se permiten archivos PDF");
        }

        String key = "subjects/" + subjectId + "/" + UUID.randomUUID() + ".pdf";
        storageService.upload(key, bytes, "application/pdf");

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "contenido.pdf";
        SubjectFile entity = new SubjectFile(null, subject, key, originalName, "application/pdf",
            file.getSize(), LocalDateTime.now());
        return toDTO(fileRepository.save(entity));
    }

    public List<SubjectFileResponseDTO> list(Long subjectId) {
        if (!subjectRepository.existsById(subjectId)) {
            throw new NotFoundException("Materia no encontrada con id: " + subjectId);
        }
        return fileRepository.findBySubjectIdOrderByUploadedAtDesc(subjectId).stream().map(this::toDTO).toList();
    }

    public SubjectFileResponseDTO get(Long subjectId, Long fileId) {
        return toDTO(fileRepository.findByIdAndSubjectId(fileId, subjectId)
            .orElseThrow(() -> new NotFoundException("Archivo no encontrado")));
    }

    @Transactional
    public void delete(Long subjectId, Long fileId) {
        SubjectFile file = fileRepository.findByIdAndSubjectId(fileId, subjectId)
            .orElseThrow(() -> new NotFoundException("Archivo no encontrado"));
        fileRepository.delete(file);
        storageService.delete(file.getObjectKey());
    }

    /** Borra los objetos del bucket de una materia (se llama antes de borrar la materia). */
    public void deleteObjectsOfSubject(Long subjectId) {
        fileRepository.findBySubjectIdOrderByUploadedAtDesc(subjectId)
            .forEach(f -> storageService.delete(f.getObjectKey()));
    }

    private SubjectFileResponseDTO toDTO(SubjectFile f) {
        return new SubjectFileResponseDTO(f.getId(), f.getSubject().getId(), f.getObjectKey(), f.getOriginalName(),
            f.getContentType(), f.getSizeBytes(), f.getUploadedAt(),
            storageService.presignedUrl(f.getObjectKey(), f.getOriginalName()), storageService.getUrlExpirationSeconds());
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) { super(message); }
    }

    public static class FileTooLargeException extends RuntimeException {
        public FileTooLargeException(String message) { super(message); }
    }
}
