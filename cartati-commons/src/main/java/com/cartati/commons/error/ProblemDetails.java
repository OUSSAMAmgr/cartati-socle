package com.cartati.commons.error;

import java.net.URI;
import java.time.Instant;

import com.cartati.commons.web.TransactionContext;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/**
 * Construction des réponses d'erreur RFC 7807 communes aux services CARTATI.
 * Propriétés ajoutées : {@code code} (stable, contractuel), {@code timestamp} (ISO 8601 UTC)
 * et {@code transactionId} quand la requête en porte un.
 */
public final class ProblemDetails {

    public static final String CODE = "code";
    public static final String TIMESTAMP = "timestamp";
    public static final String TRANSACTION_ID = "transactionId";

    private ProblemDetails() {
    }

    public static ProblemDetail of(HttpStatusCode status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:cartati:error:" + code));
        problem.setTitle(code);
        problem.setProperty(CODE, code);
        problem.setProperty(TIMESTAMP, Instant.now().toString());
        TransactionContext.current().ifPresent(id -> problem.setProperty(TRANSACTION_ID, id.toString()));
        return problem;
    }

    public static ProblemDetail of(BusinessException ex) {
        return of(ex.getStatus(), ex.getCode(), ex.getMessage());
    }
}
