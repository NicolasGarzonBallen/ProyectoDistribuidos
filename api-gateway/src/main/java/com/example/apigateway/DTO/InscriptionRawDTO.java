package com.example.apigateway.DTO;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

/** Espejo minimo de lo que devuelve inscription-service (ya trae las notas). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InscriptionRawDTO {
    private Long id;
    private Long cursoId;
    private String period;
    private String status;
    private List<GradeRawDTO> grades;
}
