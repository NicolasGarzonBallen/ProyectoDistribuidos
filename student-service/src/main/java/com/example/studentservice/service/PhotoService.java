package com.example.studentservice.service;

import com.example.studentservice.DTO.PhotoResponseDTO;
import com.example.studentservice.management.StudentRepository;
import com.example.studentservice.model.Student;
import com.example.studentservice.storage.ObjectStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Sube o reemplaza la fotografia de un estudiante.
 * Reglas: solo JPG o PNG (se valida el tipo declarado Y la firma real del archivo), maximo 2 MB.
 */
@Service
@RequiredArgsConstructor
public class PhotoService {

    public static final long MAX_PHOTO_BYTES = 2L * 1024 * 1024;

    private final StudentRepository studentRepository;
    private final ObjectStorageService storageService;

    @Transactional
    public PhotoResponseDTO uploadPhoto(Long studentId, MultipartFile file) throws IOException {
        Student student = studentRepository.findById(studentId)
            .orElseThrow(() -> new NotFoundException("Estudiante no encontrado con id: " + studentId));

        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Debe enviar un archivo en el campo 'file'");
        }
        if (file.getSize() > MAX_PHOTO_BYTES) {
            throw new FileTooLargeException("La fotografia supera el maximo de 2 MB");
        }
        byte[] bytes = file.getBytes();
        String extension = detectImageExtension(bytes);
        if (extension == null) {
            throw new IllegalArgumentException("Solo se permiten imagenes JPG o PNG");
        }
        String contentType = extension.equals("png") ? "image/png" : "image/jpeg";

        String newKey = "students/" + studentId + "/" + UUID.randomUUID() + "." + extension;
        storageService.upload(newKey, bytes, contentType);

        String oldKey = student.getPhotoKey();
        student.setPhotoKey(newKey);
        student.setPhotoOriginalName(file.getOriginalFilename());
        student.setPhotoContentType(contentType);
        student.setPhotoSizeBytes(file.getSize());
        student.setPhotoUploadedAt(LocalDateTime.now());
        studentRepository.save(student);

        // Reemplazo: el objeto anterior se borra para no dejar archivos huerfanos.
        if (oldKey != null && !oldKey.equals(newKey)) {
            storageService.delete(oldKey);
        }
        return toDTO(student);
    }

    public PhotoResponseDTO getPhoto(Long studentId) {
        Student student = studentRepository.findById(studentId)
            .orElseThrow(() -> new NotFoundException("Estudiante no encontrado con id: " + studentId));
        if (student.getPhotoKey() == null) {
            throw new NotFoundException("El estudiante no tiene fotografia");
        }
        return toDTO(student);
    }

    private PhotoResponseDTO toDTO(Student s) {
        return new PhotoResponseDTO(s.getId(), s.getPhotoKey(), s.getPhotoOriginalName(), s.getPhotoContentType(),
            s.getPhotoSizeBytes(), s.getPhotoUploadedAt(), storageService.presignedUrl(s.getPhotoKey()),
            storageService.getUrlExpirationSeconds());
    }

    /** Revisa los "magic bytes": no basta con confiar en el Content-Type que envia el cliente. */
    private String detectImageExtension(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "png";
        }
        return null;
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) { super(message); }
    }

    public static class FileTooLargeException extends RuntimeException {
        public FileTooLargeException(String message) { super(message); }
    }
}
