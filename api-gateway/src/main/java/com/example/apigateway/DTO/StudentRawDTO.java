package com.example.apigateway.DTO;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Espejo minimo de lo que devuelve student-service. Vive solo aqui: el
 *  Gateway no importa clases de otros modulos (regla de independencia). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class StudentRawDTO {
    private Long id;
    private String name;
    private String lastName;
    private String programName;
    private String photoUrl;
}
