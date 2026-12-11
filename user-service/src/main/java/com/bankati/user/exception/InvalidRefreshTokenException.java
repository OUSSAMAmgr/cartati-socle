package com.bankati.user.exception;

import org.springframework.http.HttpStatus;

/** Refresh token inconnu, expiré ou déjà utilisé : l'utilisateur doit se reconnecter. */
public class InvalidRefreshTokenException extends BusinessException {

    public InvalidRefreshTokenException() {
        super("INVALID_REFRESH_TOKEN", HttpStatus.UNAUTHORIZED, "Session expirée : reconnectez-vous");
    }
}
