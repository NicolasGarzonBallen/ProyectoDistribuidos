package com.example.studentservice.config;

import com.example.studentservice.service.ProgramaService;
import com.example.studentservice.service.StudentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Carga los 8 programas y los 1000 estudiantes de prueba al arrancar si la base
 * esta vacia. En la nube el modulo es privado (solo el Gateway lo ve), asi que
 * /api/initialize/* no es accesible desde fuera: por eso se hace aqui. SEED_DATA=false lo desactiva.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "seed.data", havingValue = "true", matchIfMissing = true)
public class DataSeeder implements CommandLineRunner {
    private final ProgramaService programaService;
    private final StudentService studentService;

    @Override
    public void run(String... args) {
        programaService.initializePrograms();
        studentService.initializeStudents();
        log.info("Datos de prueba de estudiantes verificados");
    }
}
