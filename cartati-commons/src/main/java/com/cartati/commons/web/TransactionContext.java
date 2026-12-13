package com.cartati.commons.web;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.MDC;

import com.cartati.commons.tracing.TransactionTracing;

/**
 * Le {@code transactionId} de la requête en cours, porté par le MDC (donc présent dans chaque ligne de log).
 * Il est généré par l'équipe A et transmis inchangé jusqu'à l'équipe C.
 */
public final class TransactionContext {

    public static final String HEADER = "X-Transaction-Id";
    public static final String MDC_KEY = "transactionId";

    private TransactionContext() {
    }

    public static Optional<UUID> current() {
        return parse(MDC.get(MDC_KEY));
    }

    /**
     * Place {@code transactionId} dans le MDC jusqu'à la fermeture du scope (try-with-resources).
     * Usage typique : consommateur Kafka, job batch, ou acquéreur qui vient de générer l'id.
     * Le span courant reçoit aussi le tag {@code transactionId} et l'id part en baggage W3C sur les appels
     * sortants ({@link TransactionTracing}) : on retrouve le paiement dans Jaeger.
     */
    public static Scope open(UUID transactionId) {
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, transactionId.toString());
        TransactionTracing.Scope tracing = TransactionTracing.open(transactionId);
        return () -> {
            tracing.close();
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        };
    }

    /** Un UUID valide, sinon vide : une valeur arbitraire n'entre jamais dans les logs (injection). */
    public static Optional<UUID> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value.trim()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
