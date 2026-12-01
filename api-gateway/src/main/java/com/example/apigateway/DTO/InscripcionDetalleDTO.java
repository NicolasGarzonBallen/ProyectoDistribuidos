package com.example.apigateway.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class InscripcionDetalleDTO {
    private Long id;
    private String periodo;
    private String estado;
    private CursoDTO curso;
    private List<NotaDTO> notas;
}
