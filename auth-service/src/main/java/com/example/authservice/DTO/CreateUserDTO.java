package com.example.authservice.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreateUserDTO {
    private String username;
    private String password;
    private String role;      // ADMIN, DOCENTE o ESTUDIANTE
    private Long studentId;   // obligatorio si role = ESTUDIANTE
    private Long docentId;    // obligatorio si role = DOCENTE
}
