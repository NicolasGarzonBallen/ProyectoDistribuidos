package com.example.apigateway.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class EstudianteInfoDTO {
    private Long id;
    private String nombre;
    private String programa;
    // Referencia a la fotografia: URL temporal firmada del bucket privado (null si no tiene foto).
    private String fotoUrl;
}
