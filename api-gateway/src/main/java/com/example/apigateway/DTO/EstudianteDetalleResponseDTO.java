package com.example.apigateway.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

/**
 * Forma exacta de la respuesta del endpoint de composicion GET /api/estudiantes/{id}/detalle,
 * tal como la especifica el enunciado del laboratorio (seccion 6.1).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EstudianteDetalleResponseDTO {
    private EstudianteInfoDTO estudiante;
    private List<InscripcionDetalleDTO> inscripciones;
}
