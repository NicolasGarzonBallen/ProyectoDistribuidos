package com.example.authservice.service;

import com.example.authservice.DTO.CreateUserDTO;
import com.example.authservice.management.AppUserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Al arrancar:
 *  1. Migra la columna role si una version anterior la creo como ENUM('ADMIN','ESTUDIANTE')
 *     (Hibernate no la altera con ddl-auto=update y el rol DOCENTE no cabria).
 *  2. Crea los usuarios de prueba (uno por rol) si aun no existen. Las contrasenas vienen de
 *     variables de entorno (secretos), nunca del codigo; si falta una, ese usuario no se crea.
 */
@Slf4j
@Component
public class UserSeeder implements CommandLineRunner {

    private final AuthService authService;
    private final AppUserRepository userRepository;
    private final JdbcTemplate jdbc;
    private final String adminUsername, adminPassword, studentUsername, studentPassword, docentUsername, docentPassword;
    private final Long studentId, docentId;

    public UserSeeder(AuthService authService, AppUserRepository userRepository, JdbcTemplate jdbc,
                      @Value("${seed.admin.username}") String adminUsername,
                      @Value("${seed.admin.password}") String adminPassword,
                      @Value("${seed.student.username}") String studentUsername,
                      @Value("${seed.student.password}") String studentPassword,
                      @Value("${seed.student.student-id}") Long studentId,
                      @Value("${seed.docent.username}") String docentUsername,
                      @Value("${seed.docent.password}") String docentPassword,
                      @Value("${seed.docent.docent-id}") Long docentId) {
        this.authService = authService;
        this.userRepository = userRepository;
        this.jdbc = jdbc;
        this.adminUsername = adminUsername;
        this.adminPassword = adminPassword;
        this.studentUsername = studentUsername;
        this.studentPassword = studentPassword;
        this.studentId = studentId;
        this.docentUsername = docentUsername;
        this.docentPassword = docentPassword;
        this.docentId = docentId;
    }

    @Override
    public void run(String... args) {
        migrateRoleColumn();
        seed(adminUsername, adminPassword, "ADMIN", null, null);
        seed(studentUsername, studentPassword, "ESTUDIANTE", studentId, null);
        seed(docentUsername, docentPassword, "DOCENTE", null, docentId);
    }

    private void migrateRoleColumn() {
        try {
            String type = jdbc.queryForObject("SELECT COLUMN_TYPE FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'app_users' AND COLUMN_NAME = 'role'", String.class);
            if (type != null && type.toLowerCase().startsWith("enum")) {
                jdbc.execute("ALTER TABLE app_users MODIFY role VARCHAR(20) NOT NULL");
                log.info("Columna app_users.role migrada de {} a VARCHAR(20) (admite el rol DOCENTE)", type);
            }
        } catch (Exception e) {
            log.warn("No se pudo revisar la columna app_users.role: {}", e.getMessage());
        }
    }

    private void seed(String username, String password, String role, Long studentId, Long docentId) {
        if (password == null || password.isBlank()) {
            log.warn("No se crea el usuario {} ({}): falta su contrasena en variables de entorno", username, role);
            return;
        }
        if (!userRepository.existsByUsername(username)) {
            authService.createUser(new CreateUserDTO(username, password, role, studentId, docentId));
            log.info("Usuario de prueba creado: {} ({})", username, role);
        }
    }
}
