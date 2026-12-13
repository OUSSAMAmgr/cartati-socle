package com.cartati.commons.tracing;

import java.util.concurrent.ExecutorService;

import io.opentelemetry.context.Context;

/**
 * Exécuteurs qui transmettent le contexte de trace (span courant + baggage {@code transactionId}) aux tâches.
 * À utiliser pour les appels sortants exécutés dans un autre thread que la requête (TimeLimiter de
 * Resilience4j) : sans cela, l'appel A→B ou B→C démarre une nouvelle trace et le paiement est coupé en deux
 * dans Jaeger. Le MDC, lui, reste recopié par l'appelant.
 */
public final class TracingExecutors {

    private TracingExecutors() {
    }

    /** Chaque tâche soumise s'exécute dans le contexte de trace du thread qui l'a soumise. */
    public static ExecutorService propagating(ExecutorService executor) {
        return Context.taskWrapping(executor);
    }
}
