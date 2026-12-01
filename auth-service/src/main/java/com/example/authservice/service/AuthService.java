package com.example.authservice.service;

import com.example.authservice.DTO.CreateUserDTO;
import com.example.authservice.DTO.LoginRequestDTO;
import com.example.authservice.DTO.LoginResponseDTO;
import com.example.authservice.DTO.UserResponseDTO;
import com.example.authservice.management.AppUserRepository;
import com.example.authservice.model.AppUser;
import com.example.authservice.model.Role;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final AppUserRepository userRepository;
    private final BCryptPasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public LoginResponseDTO login(LoginRequestDTO request) {
        if (request == null || request.getUsername() == null || request.getPassword() == null) {
            throw new InvalidCredentialsException();
        }
        AppUser user = userRepository.findByUsername(request.getUsername().trim())
            .orElseThrow(InvalidCredentialsException::new);
        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        return new LoginResponseDTO(jwtService.generate(user), "Bearer", jwtService.getExpirationSeconds(),
            user.getUsername(), user.getRole().name(), user.getStudentId(), user.getDocentId());
    }

    @Transactional
    public UserResponseDTO createUser(CreateUserDTO dto) {
        if (dto.getUsername() == null || dto.getUsername().isBlank()) {
            throw new IllegalArgumentException("username es obligatorio");
        }
        validatePassword(dto.getPassword());
        Role role;
        try {
            role = Role.valueOf(dto.getRole() == null ? "" : dto.getRole().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("role debe ser ADMIN, DOCENTE o ESTUDIANTE");
        }
        if (role == Role.ESTUDIANTE && dto.getStudentId() == null) {
            throw new IllegalArgumentException("studentId es obligatorio para el rol ESTUDIANTE");
        }
        if (role == Role.DOCENTE && dto.getDocentId() == null) {
            throw new IllegalArgumentException("docentId es obligatorio para el rol DOCENTE");
        }
        if (userRepository.existsByUsername(dto.getUsername().trim())) {
            throw new IllegalArgumentException("Ya existe el usuario " + dto.getUsername());
        }
        AppUser user = new AppUser(null, dto.getUsername().trim(), passwordEncoder.encode(dto.getPassword()), role,
            role == Role.ESTUDIANTE ? dto.getStudentId() : null,
            LocalDateTime.now(),
            role == Role.DOCENTE ? dto.getDocentId() : null);
        return toDTO(userRepository.save(user));
    }

    public List<UserResponseDTO> listUsers() {
        return userRepository.findAll().stream().map(this::toDTO).toList();
    }

    /** Un administrador no puede borrarse a si mismo ni dejar el sistema sin administradores. */
    @Transactional
    public void deleteUser(Long id, String actingUsername) {
        AppUser user = userRepository.findById(id).orElseThrow(() -> new UserNotFoundException(id));
        if (user.getUsername().equals(actingUsername)) {
            throw new IllegalStateException("No puede eliminar su propio usuario");
        }
        if (user.getRole() == Role.ADMIN && userRepository.countByRole(Role.ADMIN) <= 1) {
            throw new IllegalStateException("No se puede eliminar el ultimo administrador");
        }
        userRepository.delete(user);
    }

    /** El ADMIN restablece la contrasena de cualquier usuario (no necesita la anterior). */
    @Transactional
    public void resetPassword(Long id, String newPassword) {
        validatePassword(newPassword);
        AppUser user = userRepository.findById(id).orElseThrow(() -> new UserNotFoundException(id));
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
    }

    /** Cualquier usuario cambia SU contrasena, demostrando que conoce la actual. */
    @Transactional
    public void changeOwnPassword(String username, String currentPassword, String newPassword) {
        AppUser user = userRepository.findByUsername(username).orElseThrow(InvalidCredentialsException::new);
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("La contrasena actual no es correcta");
        }
        validatePassword(newPassword);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
    }

    private void validatePassword(String password) {
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("La contrasena debe tener al menos 8 caracteres");
        }
    }

    private UserResponseDTO toDTO(AppUser u) {
        return new UserResponseDTO(u.getId(), u.getUsername(), u.getRole().name(), u.getStudentId(), u.getDocentId(),
            u.getCreatedAt());
    }

    public static class InvalidCredentialsException extends RuntimeException {
        public InvalidCredentialsException() { super("Usuario o contrasena incorrectos"); }
    }

    public static class UserNotFoundException extends RuntimeException {
        public UserNotFoundException(Long id) { super("No existe el usuario " + id); }
    }
}
