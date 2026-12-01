package com.example.studentservice.DTO;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class StudentResponseDTO {
    private Long id;
    private String code;
    private String name;
    private String lastName;
    private String email;
    private int birthYear;
    private int entryYear;
    private Long programId;
    private String programName;
    private String status; // ACTIVO o INACTIVO (A1)
    // URL temporal firmada de la fotografia (null si no tiene foto). Vence segun STORAGE_URL_EXPIRATION_SECONDS.
    private String photoUrl;
}
