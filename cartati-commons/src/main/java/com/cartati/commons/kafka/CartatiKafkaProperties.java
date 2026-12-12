package com.cartati.commons.kafka;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réglages Kafka communs (préfixe {@code cartati.kafka}).
 *
 * @param outbox outbox transactionnelle (relais vers Kafka)
 * @param topics création des topics (le broker refuse l'auto-création)
 * @param retry  reprises d'un message en échec avant le topic {@code <topic>.DLT}
 */
@ConfigurationProperties("cartati.kafka")
public record CartatiKafkaProperties(
        @DefaultValue Outbox outbox,
        @DefaultValue Topics topics,
        @DefaultValue Retry retry
) {

    /**
     * @param relayEnabled  faux : les événements restent en base (tests sans Kafka) ; vrai par défaut
     * @param pollInterval  pause entre deux lots du relais
     * @param batchSize     événements publiés par lot
     * @param sendTimeout   attente maximale de l'accusé du broker (acks=all) pour un événement
     * @param retention     les événements publiés sont purgés après ce délai
     */
    public record Outbox(
            @DefaultValue("true") boolean relayEnabled,
            @DefaultValue("500ms") Duration pollInterval,
            @DefaultValue("100") int batchSize,
            @DefaultValue("10s") Duration sendTimeout,
            @DefaultValue("7d") Duration retention
    ) {
    }

    /**
     * @param partitions partitions de chaque topic (clé = transactionId : ordre garanti par transaction)
     * @param replicas   facteur de réplication (1 : un seul broker dans l'environnement commun)
     */
    public record Topics(
            @DefaultValue("6") int partitions,
            @DefaultValue("1") short replicas
    ) {
    }

    /**
     * @param attempts reprises d'un message en échec (erreur transitoire) avant le DLT
     * @param backoff  pause entre deux reprises
     */
    public record Retry(
            @DefaultValue("3") int attempts,
            @DefaultValue("1s") Duration backoff
    ) {
    }
}
