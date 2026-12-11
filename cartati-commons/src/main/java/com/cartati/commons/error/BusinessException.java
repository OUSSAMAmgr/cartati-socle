package com.cartati.commons.error;

import org.springframework.http.HttpStatus;

/**
 * Erreur métier attendue (même modèle que le socle user-service).
 * Chaque sous-classe porte un code stable, utilisé par les autres équipes et le frontend,
 * et un statut HTTP. {@link CartatiExceptionHandler} la convertit en ProblemDetail.
 */
public abstract class BusinessException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    protected BusinessException(String code, HttpStatus status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    protected BusinessException(String code, HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.status = status;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
