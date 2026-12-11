package com.cartati.commons.transaction;

import org.springframework.http.HttpStatus;

import com.cartati.commons.error.BusinessException;

/** Transition de statut interdite par {@link TransactionStatus#canTransitionTo}. */
public class IllegalTransitionException extends BusinessException {

    public static final String CODE = "TRANSITION_INTERDITE";

    private final TransactionStatus from;
    private final TransactionStatus to;

    public IllegalTransitionException(TransactionStatus from, TransactionStatus to) {
        super(CODE, HttpStatus.CONFLICT, "Transition interdite : " + from + " → " + to);
        this.from = from;
        this.to = to;
    }

    public TransactionStatus getFrom() {
        return from;
    }

    public TransactionStatus getTo() {
        return to;
    }
}
