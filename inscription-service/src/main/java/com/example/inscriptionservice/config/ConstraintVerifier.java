package com.example.inscriptionservice.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A2: comprueba al arrancar que las restricciones unicas existan en la base REAL (la nube).
 * Hibernate las crea al actualizar el esquema, pero si la tabla ya tuviera datos duplicados
 * fallaria en silencio; aqui se verifica, se crea si falta y se deja constancia en el log.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConstraintVerifier {
    private final JdbcTemplate jdbc;

    @EventListener(ApplicationReadyEvent.class)
    public void verify() {
        ensure("uq_insc", "ALTER TABLE inscriptions ADD CONSTRAINT uq_insc UNIQUE (student_id, curso_id)",
            "SELECT COUNT(*) FROM (SELECT student_id, curso_id FROM inscriptions GROUP BY student_id, curso_id HAVING COUNT(*) > 1) d");
        ensure("uq_insc_idempotency_key", "ALTER TABLE inscriptions ADD CONSTRAINT uq_insc_idempotency_key UNIQUE (idempotency_key)", null);
    }

    private void ensure(String name, String ddl, String duplicatesQuery) {
        try {
            Integer present = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.table_constraints " +
                "WHERE table_schema = DATABASE() AND table_name = 'inscriptions' AND constraint_name = ?", Integer.class, name);
            if (present != null && present > 0) {
                log.info("Restriccion unica {} presente en la tabla inscriptions", name);
                return;
            }
            if (duplicatesQuery != null) {
                Integer duplicates = jdbc.queryForObject(duplicatesQuery, Integer.class);
                if (duplicates != null && duplicates > 0) {
                    log.error("NO se pudo crear {}: hay {} pares (estudiante, curso) duplicados que se deben depurar", name, duplicates);
                    return;
                }
            }
            jdbc.execute(ddl);
            log.info("Restriccion unica {} creada en la tabla inscriptions", name);
        } catch (Exception e) {
            log.error("No se pudo verificar la restriccion {}: {}", name, e.getMessage());
        }
    }
}
