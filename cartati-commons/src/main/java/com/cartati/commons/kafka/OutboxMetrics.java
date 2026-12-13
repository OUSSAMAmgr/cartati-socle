package com.cartati.commons.kafka;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcTemplate;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * Santé de l'outbox, pour Grafana et les alertes (L16) :
 * <ul>
 *   <li>{@code cartati_outbox_pending_events} : événements écrits en base mais pas encore publiés sur Kafka ;</li>
 *   <li>{@code cartati_outbox_oldest_pending_age_seconds} : âge du plus ancien (0 si aucun). Un âge qui grandit =
 *       relais bloqué (Kafka arrêté, message en échec permanent : voir {@code last_error}).</li>
 * </ul>
 * Une seule requête (index partiel {@code ix_outbox_events_pending}), résultat gardé {@link #CACHE} pour que
 * plusieurs lectures rapprochées (Prometheus, actuator) ne la rejouent pas. Base indisponible : NaN.
 */
public class OutboxMetrics implements MeterBinder {

    static final Duration CACHE = Duration.ofSeconds(5);

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private volatile Snapshot last;

    private record Snapshot(Instant readAt, double pending, double oldestAgeSeconds) {
    }

    public OutboxMetrics(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("cartati.outbox.pending.events", this, m -> m.snapshot().pending())
                .description("Événements de l'outbox pas encore publiés sur Kafka")
                .register(registry);
        Gauge.builder("cartati.outbox.oldest.pending.age", this, m -> m.snapshot().oldestAgeSeconds())
                .description("Âge du plus ancien événement de l'outbox non publié")
                .baseUnit("seconds")
                .register(registry);
    }

    private Snapshot snapshot() {
        Instant now = clock.instant();
        Snapshot current = last;
        if (current != null && current.readAt().plus(CACHE).isAfter(now)) {
            return current;
        }
        Snapshot fresh;
        try {
            fresh = jdbc.queryForObject(
                    "SELECT count(*) AS pending, min(created_at) AS oldest FROM outbox_events WHERE published_at IS NULL",
                    (rs, i) -> {
                        Timestamp oldest = rs.getTimestamp("oldest");
                        double age = oldest == null ? 0
                                : Math.max(0, Duration.between(oldest.toInstant(), now).toMillis() / 1000.0);
                        return new Snapshot(now, rs.getLong("pending"), age);
                    });
        } catch (RuntimeException e) {
            fresh = new Snapshot(now, Double.NaN, Double.NaN);
        }
        last = fresh;
        return fresh;
    }
}
