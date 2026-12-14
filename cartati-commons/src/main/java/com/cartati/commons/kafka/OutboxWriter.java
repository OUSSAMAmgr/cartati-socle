package com.cartati.commons.kafka;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Transactional outbox : l'événement est INSÉRÉ dans la table {@code outbox_events}, dans la transaction qui
 * change l'état métier. Les deux sont validés ensemble ou annulés ensemble : jamais d'événement pour un état
 * annulé, jamais d'état sans son événement (même si Kafka est arrêté ou si le service plante juste après le
 * commit). {@link OutboxRelay} publie ensuite la ligne sur Kafka, autant de fois que nécessaire.
 */
public class OutboxWriter {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public OutboxWriter(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** Doit être appelé dans la transaction métier (MANDATORY) : sinon l'atomicité est perdue. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String topic, CartatiEvent event) {
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(event.eventId(), "eventId");
        Objects.requireNonNull(event.transactionId(), "transactionId");
        String payload;
        try {
            payload = json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Événement " + event.eventType() + " non sérialisable", e);
        }
        jdbc.update("INSERT INTO outbox_events (id, topic, message_key, event_type, transaction_id, payload, "
                        + "created_at, attempts) VALUES (?, ?, ?, ?, ?, ?, ?, 0)",
                event.eventId(), topic, event.transactionId().toString(), event.eventType(), event.transactionId(),
                payload, Timestamp.from(clock.instant()));
    }
}
