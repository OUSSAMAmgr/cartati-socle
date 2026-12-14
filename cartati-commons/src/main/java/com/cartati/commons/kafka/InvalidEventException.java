package com.cartati.commons.kafka;

/**
 * Message illisible ou hors contrat : le relire ne changera rien, il part directement dans le topic
 * {@code <topic>.DLT} (sans reprise) pour analyse.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
