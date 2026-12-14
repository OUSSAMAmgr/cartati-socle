package com.cartati.commons.tracing;

import java.util.Optional;
import java.util.UUID;

import com.cartati.commons.web.TransactionContext;

import io.micrometer.tracing.BaggageInScope;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

/**
 * Relie le {@code transactionId} au traçage distribué : à l'ouverture d'un
 * {@link com.cartati.commons.web.TransactionContext}, le span courant ET le span HTTP serveur de la requête
 * reçoivent le tag {@code transactionId}, et
 * l'id est placé en <em>baggage</em> W3C ({@code baggage: transactionId=...}), donc transmis à chaque appel
 * sortant (RestClient, Kafka) et retrouvé dans Jaeger sur A→B→C (recherche par tag).
 * <p>
 * Le {@link Tracer} est installé par {@link CartatiTracingAutoConfiguration} ; sans lui (pas d'actuator,
 * traçage désactivé), tout est sans effet.
 */
public final class TransactionTracing {

    /** Nom du tag de span et de l'entrée de baggage (identique au champ du MDC). */
    public static final String KEY = "transactionId";

    /** Application servlet : on peut aussi taguer le span HTTP serveur (absent dans la gateway réactive). */
    private static final boolean SERVLET = org.springframework.util.ClassUtils.isPresent(
            "jakarta.servlet.http.HttpServletRequest", TransactionTracing.class.getClassLoader());

    private static volatile Tracer tracer;

    private TransactionTracing() {
    }

    static void install(Tracer value) {
        tracer = value;
    }

    static void uninstall(Tracer value) {
        if (tracer == value) {
            tracer = null;
        }
    }

    /**
     * Tague le span courant et met l'id en baggage jusqu'à la fermeture du scope renvoyé (même thread).
     * Ne lève jamais d'exception : le traçage ne doit pas faire échouer un paiement.
     */
    public static Scope open(UUID transactionId) {
        Tracer current = tracer;
        if (current == null || transactionId == null) {
            return Scope.NONE;
        }
        String value = transactionId.toString();
        try {
            Span span = current.currentSpan();
            if (span != null) {
                span.tag(KEY, value);
            }
            if (SERVLET) {
                ServerObservationTagger.tag(KEY, value);
            }
            BaggageInScope baggage = current.createBaggageInScope(KEY, value);
            return baggage::close;
        } catch (RuntimeException e) {
            return Scope.NONE;
        }
    }

    /**
     * Le transactionId reçu en baggage par la requête en cours (appel entrant sans {@code X-Transaction-Id},
     * message Kafka), s'il est un UUID valide.
     */
    public static Optional<UUID> fromBaggage() {
        Tracer current = tracer;
        if (current == null) {
            return Optional.empty();
        }
        try {
            return TransactionContext.parse(current.getBaggage(KEY) == null ? null : current.getBaggage(KEY).get());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Scope de baggage ; {@link #close()} ne lève pas d'exception vérifiée. */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {

        Scope NONE = () -> { };

        @Override
        void close();
    }
}
