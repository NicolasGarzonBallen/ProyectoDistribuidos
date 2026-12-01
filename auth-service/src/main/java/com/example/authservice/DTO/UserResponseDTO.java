package com.example.authservice.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Nunca incluye el hash de la contrasena. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserResponseDTO {
    private Long id;
    private String username;
    private String role;
    private Long studentId;
    private Long docentId;
    private LocalDateTime createdAt;
}
