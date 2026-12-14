package com.cartati.commons.kafka;

import java.util.UUID;

/**
 * Événement publié sur Kafka (contrat : {@code contracts/events.yaml}). La clé du message est le
 * {@code transactionId} : tous les événements d'une transaction vont dans la même partition, donc dans l'ordre.
 * {@code eventId} est la clé d'idempotence des consommateurs (table {@code processed_events}).
 */
public interface CartatiEvent {

    UUID eventId();

    String eventType();

    UUID transactionId();
}
