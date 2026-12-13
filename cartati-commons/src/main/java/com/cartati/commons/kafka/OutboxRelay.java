package com.cartati.commons.kafka;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.commons.tracing.TransactionTracing;
import com.cartati.commons.web.TransactionContext;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Relais de l'outbox : publie sur Kafka les lignes de {@code outbox_events} pas encore publiées, dans l'ordre
 * d'insertion, puis les marque publiées. Garantie « au moins une fois » : si le service s'arrête entre
 * l'accusé du broker et la mise à jour de la ligne, l'événement sera republié (même {@code eventId}) et le
 * consommateur l'ignorera ({@link ProcessedEvents}).
 * <ul>
 *   <li>producteur {@code acks=all} + idempotent (voir {@link CartatiKafkaAutoConfiguration}) : un événement
 *       accusé est écrit sur toutes les répliques synchronisées, et jamais dupliqué par les reprises internes
 *       du producteur ;</li>
 *   <li>{@code FOR UPDATE SKIP LOCKED} : plusieurs répliques du service se partagent le travail sans publier la
 *       même ligne en parallèle ;</li>
 *   <li>Kafka indisponible : le lot s'arrête au premier échec (ordre conservé), les lignes restent en base et
 *       sont reprises au tour suivant ; le métier, lui, continue de fonctionner.</li>
 *   <li>chaque publication est une observation {@code cartati.outbox.publish} (span tagué {@code transactionId},
 *       parent du span producteur Kafka puis du consommateur : la trace suit l'événement jusqu'à l'autre équipe ;
 *       métrique {@code cartati_outbox_publish_seconds{topic,outcome}}).</li>
 * </ul>
 */
public class OutboxRelay implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final KafkaTemplate<String, String> kafka;
    private final CartatiKafkaProperties.Outbox settings;
    private final Clock clock;
    private final ObservationRegistry observations;

    private ScheduledExecutorService scheduler;
    private volatile boolean running;
    private Instant lastPurge = Instant.EPOCH;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate transactions, KafkaTemplate<String, String> kafka,
                       CartatiKafkaProperties properties, Clock clock) {
        this(jdbc, transactions, kafka, properties, clock, ObservationRegistry.NOOP);
    }

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate transactions, KafkaTemplate<String, String> kafka,
                       CartatiKafkaProperties properties, Clock clock, ObservationRegistry observations) {
        this.observations = observations;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.kafka = kafka;
        this.settings = properties.outbox();
        this.clock = clock;
    }

    private record Pending(UUID id, String topic, String key, String eventType, UUID transactionId, String payload) {
    }

    /**
     * Publie un lot. Une seule transaction par lot : les lignes sont verrouillées (SKIP LOCKED) le temps de
     * leur envoi, puis marquées publiées.
     *
     * @return nombre d'événements publiés
     */
    public int relayBatch() {
        Integer published = transactions.execute(status -> {
            List<Pending> batch = jdbc.query("SELECT id, topic, message_key, event_type, transaction_id, payload "
                            + "FROM outbox_events WHERE published_at IS NULL ORDER BY created_at, id LIMIT ? "
                            + "FOR UPDATE SKIP LOCKED",
                    (rs, i) -> new Pending(rs.getObject("id", UUID.class), rs.getString("topic"),
                            rs.getString("message_key"), rs.getString("event_type"),
                            rs.getObject("transaction_id", UUID.class), rs.getString("payload")),
                    settings.batchSize());
            int sent = 0;
            for (Pending event : batch) {
                if (!publish(event)) {
                    break;
                }
                sent++;
            }
            return sent;
        });
        return published == null ? 0 : published;
    }

    private boolean publish(Pending event) {
        Observation observation = Observation.createNotStarted("cartati.outbox.publish", observations)
                .contextualName("outbox " + event.topic())
                .lowCardinalityKeyValue("topic", event.topic())
                .lowCardinalityKeyValue("outcome", "SUCCESS")
                .highCardinalityKeyValue(TransactionTracing.KEY, event.transactionId().toString())
                .highCardinalityKeyValue("event.type", event.eventType())
                .start();
        try (Observation.Scope scope = observation.openScope()) {
            boolean published = send(event);
            if (!published) {
                observation.lowCardinalityKeyValue("outcome", "FAILURE");
            }
            return published;
        } finally {
            observation.stop();
        }
    }

    private boolean send(Pending event) {
        try (TransactionContext.Scope ignored = TransactionContext.open(event.transactionId())) {
            ProducerRecord<String, String> record = new ProducerRecord<>(event.topic(), event.key(), event.payload());
            record.headers().add(KafkaHeaders.EVENT_ID, KafkaHeaders.bytes(event.id().toString()));
            record.headers().add(KafkaHeaders.EVENT_TYPE, KafkaHeaders.bytes(event.eventType()));
            record.headers().add(KafkaHeaders.TRANSACTION_ID, KafkaHeaders.bytes(event.transactionId().toString()));
            try {
                kafka.send(record).get(settings.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                markFailed(event, e);
                return false;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                markFailed(event, e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e);
                return false;
            }
            jdbc.update("UPDATE outbox_events SET published_at = ?, attempts = attempts + 1, last_error = NULL "
                    + "WHERE id = ?", Timestamp.from(clock.instant()), event.id());
            log.debug("Événement {} publié sur {}", event.eventType(), event.topic());
            return true;
        }
    }

    private void markFailed(Pending event, Throwable error) {
        String message = error.getClass().getSimpleName() + ": " + error.getMessage();
        jdbc.update("UPDATE outbox_events SET attempts = attempts + 1, last_error = ? WHERE id = ?",
                message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message, event.id());
        log.warn("Publication de {} sur {} en échec, reprise au prochain tour : {}", event.eventType(), event.topic(),
                message);
    }

    /** Supprime les événements publiés depuis plus que la rétention (au plus une fois par heure). */
    public int purge() {
        Instant now = clock.instant();
        lastPurge = now;
        return jdbc.update("DELETE FROM outbox_events WHERE published_at < ?",
                Timestamp.from(now.minus(settings.retention())));
    }

    private void tick() {
        try {
            int sent;
            do {
                sent = relayBatch();
            } while (running && sent == settings.batchSize());
            if (clock.instant().isAfter(lastPurge.plusSeconds(3600))) {
                purge();
            }
        } catch (RuntimeException e) {
            // Base indisponible, par exemple : le tour suivant réessaiera
            log.warn("Relais de l'outbox interrompu : {}", e.getMessage());
        }
    }

    @Override
    public void start() {
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "outbox-relay");
            thread.setDaemon(true);
            return thread;
        });
        running = true;
        long delay = settings.pollInterval().toMillis();
        scheduler.scheduleWithFixedDelay(this::tick, delay, delay, TimeUnit.MILLISECONDS);
        log.info("Relais de l'outbox démarré (toutes les {} ms, lots de {})", delay, settings.batchSize());
    }

    @Override
    public void stop() {
        running = false;
        if (scheduler != null) {
            scheduler.shutdown();
            try {
                if (!scheduler.awaitTermination(settings.sendTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                    scheduler.shutdownNow();
                }
            } catch (InterruptedException e) {
                scheduler.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Démarre après les autres composants (conteneurs Kafka compris) et s'arrête avant eux. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }
}
