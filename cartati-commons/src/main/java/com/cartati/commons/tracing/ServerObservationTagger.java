package com.cartati.commons.tracing;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.ServerHttpObservationFilter;

import io.micrometer.common.KeyValue;

/**
 * Tague l'observation HTTP serveur de la requête en cours (span « http post /api/... »), même quand le
 * {@code transactionId} n'est connu que dans le contrôleur, sous un span enfant (sécurité). Chargée seulement
 * dans une application servlet (voir {@link TransactionTracing}).
 */
final class ServerObservationTagger {

    private ServerObservationTagger() {
    }

    static void tag(String key, String value) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            ServerHttpObservationFilter.findObservationContext(servlet.getRequest())
                    .ifPresent(context -> context.addHighCardinalityKeyValue(KeyValue.of(key, value)));
        }
    }
}
