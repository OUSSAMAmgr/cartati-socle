package com.cartati.commons.kafka;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;

import com.cartati.commons.web.TransactionContext;

/** En-têtes posés par le relais de l'outbox sur chaque message. */
public final class KafkaHeaders {

    public static final String EVENT_ID = "eventId";
    public static final String EVENT_TYPE = "eventType";
    /** Même nom que l'en-tête HTTP : le transactionId suit le message jusqu'au consommateur (MDC). */
    public static final String TRANSACTION_ID = TransactionContext.HEADER;

    private KafkaHeaders() {
    }

    public static Optional<String> value(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? Optional.empty() : Optional.of(new String(header.value(), StandardCharsets.UTF_8));
    }

    /** transactionId du message (en-tête, sinon clé), seulement s'il s'agit d'un UUID valide. */
    public static Optional<UUID> transactionId(ConsumerRecord<?, ?> record) {
        Optional<UUID> fromHeader = value(record, TRANSACTION_ID).flatMap(TransactionContext::parse);
        return fromHeader.isPresent() ? fromHeader
                : TransactionContext.parse(record.key() == null ? null : record.key().toString());
    }

    static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
