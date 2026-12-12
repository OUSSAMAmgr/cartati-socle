package com.bankati.user.exception;

import org.springframework.http.HttpStatus;

public class UnsupportedGrantTypeException extends BusinessException {

    public UnsupportedGrantTypeException() {
        super("UNSUPPORTED_GRANT_TYPE", HttpStatus.BAD_REQUEST, "Seul grant_type=client_credentials est accepté");
    }
}
