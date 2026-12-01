package com.example.inscriptionservice.service;

import com.example.inscriptionservice.DTO.GradeDTO;
import com.example.inscriptionservice.DTO.GradeResponseDTO;
import com.example.inscriptionservice.exception.InscriptionException;
import com.example.inscriptionservice.management.GradeRepository;
import com.example.inscriptionservice.management.InscriptionRepository;
import com.example.inscriptionservice.model.Grade;
import com.example.inscriptionservice.model.Inscription;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
@RequiredArgsConstructor
public class GradeService {
    private final GradeRepository gradeRepository;
    private final InscriptionRepository inscriptionRepository;

    public List<GradeResponseDTO> getByInscription(Long inscriptionId) {
        return gradeRepository.findByInscriptionId(inscriptionId).stream()
            .map(g -> new GradeResponseDTO(g.getId(), g.getType(), g.getValue())).toList();
    }

    /**
     * Escala colombiana: 0.0 a 5.0. No se califica una inscripcion cancelada (422).
     */
    @Transactional
    public GradeResponseDTO addGrade(Long inscriptionId, GradeDTO dto) {
        Inscription inscription = inscriptionRepository.findById(inscriptionId)
            .orElseThrow(() -> InscriptionException.notFound("Inscripcion no encontrada con id: " + inscriptionId));
        if (dto == null || dto.getType() == null || dto.getType().isBlank()) {
            throw new IllegalArgumentException("El tipo de nota es obligatorio (ej. Parcial 1)");
        }
        if (dto.getValue() == null || dto.getValue() < 0.0 || dto.getValue() > 5.0) {
            throw new IllegalArgumentException("La nota debe estar entre 0.0 y 5.0");
        }
        if ("cancelada".equalsIgnoreCase(inscription.getStatus())) {
            throw InscriptionException.unprocessable("No se puede calificar una inscripcion cancelada").withType("InscripcionCancelada");
        }
        Grade grade = new Grade();
        grade.setType(dto.getType().trim());
        grade.setValue(Math.round(dto.getValue() * 10.0) / 10.0);
        grade.setInscription(inscription);
        Grade saved = gradeRepository.save(grade);
        return new GradeResponseDTO(saved.getId(), saved.getType(), saved.getValue());
    }

    @Transactional
    public void deleteGrade(Long gradeId) {
        if (!gradeRepository.existsById(gradeId)) {
            throw InscriptionException.notFound("Nota no encontrada con id: " + gradeId);
        }
        gradeRepository.deleteById(gradeId);
    }
}
