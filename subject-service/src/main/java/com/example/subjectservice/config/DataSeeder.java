package com.example.subjectservice.config;

import com.example.subjectservice.service.SubjectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Carga las 50 materias de Sistemas al arrancar si la base esta vacia.
 * SEED_SYSTEMS_PROGRAM_ID es el id del programa "Ingenieria de Sistemas y Computacion"
 * en student-service (8 si los programas se crearon con su DataSeeder). SEED_DATA=false lo desactiva.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "seed.data", havingValue = "true", matchIfMissing = true)
public class DataSeeder implements CommandLineRunner {
    private final SubjectService subjectService;

    @Value("${seed.systems-program-id}")
    private Long systemsProgramId;

    @Override
    public void run(String... args) {
        subjectService.initializeSystemsSubjects(systemsProgramId);
        log.info("Datos de prueba de materias verificados");
    }
}
