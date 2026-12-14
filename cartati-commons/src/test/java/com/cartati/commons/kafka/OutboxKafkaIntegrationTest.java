package com.cartati.commons.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.stereotype.Component;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Outbox, relais, consommateur idempotent et DLT sur un vrai PostgreSQL et un vrai Kafka (même image que
 * l'environnement commun). Docker requis.
 */
@SpringBootTest(classes = OutboxKafkaIntegrationTest.KafkaTestApplication.class, properties = {
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:kafka/schema.sql",
        "cartati.kafka.outbox.poll-interval=200ms",
        "cartati.kafka.retry.attempts=1",
        "cartati.kafka.retry.backoff=100ms",
        "cartati.kafka.topics.partitions=2",
        "logging.level.org.apache.kafka=WARN"
})
class OutboxKafkaIntegrationTest {

    static final String TOPIC = "test.events";

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void kafka(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    record TestEvent(UUID eventId, String eventType, UUID transactionId, String note) implements CartatiEvent {
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class KafkaTestApplication {

        @Bean
        KafkaAdmin.NewTopics testTopics(CartatiTopics topics) {
            return topics.declare(TOPIC);
        }

        @Bean
        TestListener testListener(ProcessedEvents processed, JdbcTemplate jdbc, TransactionTemplate transactions,
                                  ObjectMapper json) {
            return new TestListener(processed, jdbc, transactions, json);
        }
    }

    /** Consommateur type : idempotent (processed_events) et effet métier dans la même transaction. */
    @Component
    static class TestListener {
        private final ProcessedEvents processed;
        private final JdbcTemplate jdbc;
        private final TransactionTemplate transactions;
        private final ObjectMapper json;

        TestListener(ProcessedEvents processed, JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper json) {
            this.processed = processed;
            this.jdbc = jdbc;
            this.transactions = transactions;
            this.json = json;
        }

        @KafkaListener(topics = TOPIC, groupId = "commons-test")
        void on(ConsumerRecord<String, String> record) throws Exception {
            JsonNode event;
            try {
                event = json.readTree(record.value());
            } catch (Exception e) {
                throw new InvalidEventException("illisible", e);
            }
            if (!event.hasNonNull("eventId")) {
                throw new InvalidEventException("eventId absent");
            }
            UUID eventId = UUID.fromString(event.get("eventId").asText());
            transactions.executeWithoutResult(status -> {
                if (processed.firstDelivery(eventId, "commons-test")) {
                    jdbc.update("INSERT INTO received_events (event_id, note) VALUES (?, ?)", eventId,
                            event.path("note").asText());
                }
            });
        }
    }

    @Autowired
    OutboxWriter writer;
    @Autowired
    OutboxRelay relay;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate transactions;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    ProducerFactory<String, String> producerFactory;
    @Autowired
    CartatiKafkaProperties properties;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM received_events");
    }

    private TestEvent event(String note) {
        return new TestEvent(UUID.randomUUID(), "TestHappened", UUID.randomUUID(), note);
    }

    private int received(UUID eventId) {
        return jdbc.queryForObject("SELECT count(*) FROM received_events WHERE event_id = ?", Integer.class, eventId);
    }

    @Test
    void committed_event_is_published_with_its_headers_and_consumed() {
        TestEvent event = event("commit");
        transactions.executeWithoutResult(status -> writer.enqueue(TOPIC, event));

        await().atMost(Duration.ofSeconds(20)).until(() -> received(event.eventId()) == 1);
        Instant published = jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id = ?",
                Instant.class, event.eventId());
        assertThat(published).isNotNull();

        ConsumerRecord<String, String> record = readOne(TOPIC, "headers-" + UUID.randomUUID(), event.eventId());
        assertThat(record.key()).isEqualTo(event.transactionId().toString());
        assertThat(KafkaHeaders.value(record, KafkaHeaders.EVENT_ID)).contains(event.eventId().toString());
        assertThat(KafkaHeaders.value(record, KafkaHeaders.EVENT_TYPE)).contains("TestHappened");
        assertThat(KafkaHeaders.transactionId(record)).contains(event.transactionId());
    }

    @Test
    void rolled_back_business_transaction_publishes_nothing() {
        TestEvent event = event("rollback");
        transactions.executeWithoutResult(status -> {
            writer.enqueue(TOPIC, event);
            status.setRollbackOnly();
        });

        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE id = ?", Integer.class,
                event.eventId())).isZero();
    }

    @Test
    void enqueue_outside_a_transaction_is_refused() {
        assertThatThrownBy(() -> writer.enqueue(TOPIC, event("hors transaction")))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void same_event_delivered_twice_is_processed_once() throws Exception {
        TestEvent event = event("doublon");
        String payload = new ObjectMapper().writeValueAsString(event);
        // Relais rejoué (crash entre l'accusé du broker et la mise à jour de la ligne) : même eventId deux fois
        kafka.send(TOPIC, event.transactionId().toString(), payload).get();
        kafka.send(TOPIC, event.transactionId().toString(), payload).get();
        TestEvent marker = event("après");
        kafka.send(TOPIC, event.transactionId().toString(), new ObjectMapper().writeValueAsString(marker)).get();

        await().atMost(Duration.ofSeconds(20)).until(() -> received(marker.eventId()) == 1);
        assertThat(received(event.eventId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?", Integer.class,
                event.eventId())).isEqualTo(1);
    }

    @Test
    void unreadable_message_goes_to_the_dead_letter_topic() throws Exception {
        String key = UUID.randomUUID().toString();
        kafka.send(TOPIC, key, "pas du json {").get();

        ConsumerRecord<String, String> dead = readOne(TOPIC + CartatiTopics.DLT_SUFFIX, "dlt-" + key, null, key);
        assertThat(dead.value()).isEqualTo("pas du json {");
    }

    @Test
    void producer_waits_for_all_replicas_and_is_idempotent() {
        Map<String, Object> config = producerFactory.getConfigurationProperties();
        assertThat(config.get(ProducerConfig.ACKS_CONFIG)).isEqualTo("all");
        assertThat(config.get(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG)).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void unreachable_broker_keeps_the_event_pending_for_the_next_round() {
        KafkaTemplate<String, String> down = mock(KafkaTemplate.class);
        when(down.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker absent")));
        OutboxRelay failing = new OutboxRelay(jdbc, transactions, down, properties, Clock.systemUTC());
        TestEvent event = event("panne");
        // Le vrai relais ne doit pas la publier pendant le test : ligne insérée « dans le futur » puis lue
        // directement par le relais en panne, seul à la voir avant elle (ORDER BY created_at)
        jdbc.update("INSERT INTO outbox_events (id, topic, message_key, event_type, transaction_id, payload, "
                + "created_at, attempts) VALUES (?, ?, ?, ?, ?, ?, ?, 0)", event.eventId(), TOPIC,
                event.transactionId().toString(), "TestHappened", event.transactionId(), "{}",
                java.sql.Timestamp.from(Instant.parse("2000-01-01T00:00:00Z")));
        relay.stop();
        try {
            assertThat(failing.relayBatch()).isZero();
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT published_at, attempts, last_error FROM outbox_events WHERE id = ?", event.eventId());
            assertThat(row.get("published_at")).isNull();
            assertThat(row.get("attempts")).isEqualTo(1);
            assertThat((String) row.get("last_error")).contains("broker absent");

            // Métriques (Grafana) : l'événement bloqué se voit, avec son âge
            io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
                    new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
            new OutboxMetrics(jdbc, Clock.systemUTC()).bindTo(meters);
            assertThat(meters.get("cartati.outbox.pending.events").gauge().value()).isGreaterThanOrEqualTo(1);
            assertThat(meters.get("cartati.outbox.oldest.pending.age").gauge().value())
                    .isGreaterThan(Duration.ofDays(365).toSeconds());
        } finally {
            jdbc.update("DELETE FROM outbox_events WHERE id = ?", event.eventId());
            relay.start();
        }
    }

    private ConsumerRecord<String, String> readOne(String topic, String group, UUID eventId) {
        return readOne(topic, group, eventId, null);
    }

    /** Lit le topic depuis le début avec un groupe neuf jusqu'à trouver le message voulu. */
    private ConsumerRecord<String, String> readOne(String topic, String group, UUID eventId, String key) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, group,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> record : records) {
                    boolean matches = eventId != null
                            ? KafkaHeaders.value(record, KafkaHeaders.EVENT_ID).equals(java.util.Optional.of(eventId.toString()))
                            : key.equals(record.key());
                    if (matches) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("message introuvable sur " + topic);
    }
}
