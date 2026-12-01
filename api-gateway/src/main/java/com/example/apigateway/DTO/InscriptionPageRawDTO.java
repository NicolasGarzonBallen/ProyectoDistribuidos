package com.example.apigateway.DTO;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

/** Espejo de PaginationResponseDTO<InscriptionResponseDTO> de inscription-service.
 *  Solo nos interesa el arreglo "content"; el resto de campos de paginacion
 *  se ignoran (ignoreUnknown = true). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InscriptionPageRawDTO {
    private List<InscriptionRawDTO> content;
}
