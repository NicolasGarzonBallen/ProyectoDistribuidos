package com.example.apigateway.client;

import lombok.Getter;

/** Se lanza cuando, tras agotar los reintentos, un modulo sigue sin responder. */
@Getter
public class GatewayUnavailableException extends RuntimeException {
    private final String service;
    private final int lastKnownStatus; // -1 si nunca hubo respuesta (ni siquiera un error HTTP)

    public GatewayUnavailableException(String service, int lastKnownStatus, String message) {
        super(message);
        this.service = service;
        this.lastKnownStatus = lastKnownStatus;
    }
}
