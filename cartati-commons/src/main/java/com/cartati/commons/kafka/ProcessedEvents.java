package com.cartati.commons.kafka;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Consommateur idempotent : Kafka livre « au moins une fois » (relais rejoué, rééquilibrage, commit d'offset
 * perdu), donc un même événement peut arriver plusieurs fois. Le consommateur inscrit {@code eventId} dans
 * {@code processed_events} DANS la transaction de son traitement : la seconde livraison trouve la ligne et ne
 * refait rien ; si le traitement échoue, l'inscription est annulée avec lui et l'événement sera repris.
 */
public class ProcessedEvents {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ProcessedEvents(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Vrai à la première livraison de l'événement pour ce consommateur, faux pour un doublon. Deux livraisons
     * simultanées : la seconde attend la première sur la clé primaire, puis reçoit faux.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstDelivery(UUID eventId, String consumer) {
        return jdbc.update("INSERT INTO processed_events (event_id, consumer, processed_at) VALUES (?, ?, ?) "
                + "ON CONFLICT DO NOTHING", eventId, consumer, Timestamp.from(clock.instant())) == 1;
    }
}
