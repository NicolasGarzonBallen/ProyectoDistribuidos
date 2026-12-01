package com.example.apigateway.controller;

import com.example.apigateway.DTO.EstudianteDetalleResponseDTO;
import com.example.apigateway.client.GatewayUnavailableException;
import com.example.apigateway.service.CompositionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Unico endpoint del Gateway con logica propia (patron BFF). A diferencia del
 * enrutamiento simple, SI se documenta en Swagger porque orquesta 3 modulos
 * en una sola respuesta (seccion 6.1 del enunciado).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Composicion (BFF)", description = "Endpoint propio del Gateway que combina los 3 modulos en un solo JSON")
public class CompositionController {

    private final CompositionService compositionService;

    @GetMapping("/api/estudiantes/{id}/detalle")
    @Operation(
        summary = "Detalle completo de un estudiante: sus inscripciones, cada curso y su docente",
        description = """
            Orquesta 5 llamadas a los 3 modulos y devuelve un solo JSON combinado (patron BFF):

            1. GET Estudiante/{id} al modulo Estudiantes.
            2. GET Inscripciones?estudianteId={id} al modulo Inscripciones (ya trae las notas de cada inscripcion).
            3. Por cada inscripcion, GET Curso/{cursoId} al modulo Materias.
            4. Por cada curso, GET Docente/{docenteId} al modulo Materias.
            5. El Gateway ensambla todo en la respuesta.

            Cada una de estas llamadas tiene tolerancia a fallos: si un modulo no responde,
            se reintenta hasta 5 veces esperando 5 segundos entre intentos antes de fallar.
            """
    )
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Detalle compuesto exitosamente",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = EstudianteDetalleResponseDTO.class),
                examples = @ExampleObject(value = """
                    {
                      "estudiante": { "id": 12, "nombre": "Laura Gomez", "programa": "Ingenieria de Sistemas y Computacion" },
                      "inscripciones": [
                        {
                          "id": 45, "periodo": "2026-2", "estado": "activa",
                          "curso": {
                            "id": 7, "nombre": "Sistemas Distribuidos",
                            "horario": "Lunes-Miercoles 8:00-10:00",
                            "docente": { "id": 3, "nombre": "Prof. Andres Vargas" }
                          },
                          "notas": [ { "tipo": "Parcial 1", "valor": 4.2 }, { "tipo": "Quiz 1", "valor": 4.5 } ]
                        }
                      ]
                    }
                    """))),
        @ApiResponse(responseCode = "503", description = "Alguno de los 3 modulos no respondio tras 5 reintentos")
    })
    public ResponseEntity<?> getStudentDetail(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(compositionService.getStudentDetail(id));
        } catch (GatewayUnavailableException e) {
            return ResponseEntity.status(503).body(new ErrorBody(e));
        }
    }

    /** Cuerpo de error simple para cuando un modulo no responde. */
    record ErrorBody(String error, String servicio, int codigo, String mensaje, String sugerencia) {
        ErrorBody(GatewayUnavailableException e) {
            this("Servicio no disponible", e.getService(),
                e.getLastKnownStatus() > 0 ? e.getLastKnownStatus() : 503,
                e.getMessage(), "Por favor intente nuevamente mas tarde");
        }
    }
}
