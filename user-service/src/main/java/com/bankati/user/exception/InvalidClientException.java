package com.bankati.user.exception;

import org.springframework.http.HttpStatus;

/** Service inconnu ou secret incorrect (client credentials). Même erreur dans les deux cas. */
public class InvalidClientException extends BusinessException {

    public InvalidClientException() {
        super("INVALID_CLIENT", HttpStatus.UNAUTHORIZED, "Identifiants de service incorrects");
    }
}
