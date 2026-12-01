package com.example.inscriptionservice.service;

import com.example.inscriptionservice.management.InscriptionRepository;
import com.example.inscriptionservice.management.RecordStatusRepository;
import com.example.inscriptionservice.model.Inscription;
import com.example.inscriptionservice.model.RecordStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Guarda la inscripcion y su primer registro de historial en UNA transaccion propia.
 * Esta separado del servicio para que, si la base rechaza la fila (restriccion unica),
 * el error salga de aqui con la transaccion ya revertida y el servicio pueda compensar
 * (devolver el cupo) sin arrastrar una transaccion marcada como fallida.
 */
@Component
@RequiredArgsConstructor
public class InscriptionWriter {
    private final InscriptionRepository inscriptionRepository;
    private final RecordStatusRepository recordStatusRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Inscription insert(Long studentId, Long cursoId, String period, String idempotencyKey) {
        Inscription inscription = new Inscription();
        inscription.setStudentId(studentId);
        inscription.setCursoId(cursoId);
        inscription.setPeriod(period);
        inscription.setStatus("activa");
        inscription.setIdempotencyKey(idempotencyKey);
        Inscription saved = inscriptionRepository.saveAndFlush(inscription);

        RecordStatus initialStatus = new RecordStatus();
        initialStatus.setPreviousStatus(null);
        initialStatus.setNewStatus("activa");
        initialStatus.setReason("Inscripcion creada");
        initialStatus.setInscription(saved);
        recordStatusRepository.save(initialStatus);
        return saved;
    }
}
