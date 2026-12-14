package com.cartati.commons.kafka;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.DefaultKafkaConsumerFactoryCustomizer;
import org.springframework.boot.autoconfigure.kafka.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.FixedBackOff;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.observation.ObservationRegistry;

/**
 * Kafka pour tous les services d'équipe, actif dès que spring-kafka est sur le classpath :
 * <ul>
 *   <li>producteur {@code acks=all}, {@code enable.idempotence=true} (imposés, pas seulement par défaut) ;</li>
 *   <li>consommateur {@code auto.offset.reset=earliest} : un groupe qui démarre après la publication lit quand
 *       même les événements ; offsets validés par Spring après le traitement (jamais avant) ;</li>
 *   <li>erreurs : {@code retry.attempts} reprises espacées, puis le message part dans {@code <topic>.DLT} ;
 *       message illisible ({@link InvalidEventException}) : DLT directement ;</li>
 *   <li>avec une base (JdbcTemplate) : {@link OutboxWriter}, {@link OutboxRelay} et {@link ProcessedEvents}.
 *       Tables {@code outbox_events} et {@code processed_events} : migration Flyway du service (DDL dans le
 *       README de cartati-commons).</li>
 * </ul>
 */
@AutoConfiguration(after = {KafkaAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
        TransactionAutoConfiguration.class})
@ConditionalOnClass(KafkaTemplate.class)
@EnableConfigurationProperties(CartatiKafkaProperties.class)
public class CartatiKafkaAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CartatiKafkaAutoConfiguration.class);

    @Bean
    public DefaultKafkaProducerFactoryCustomizer cartatiProducerSettings() {
        return factory -> {
            Map<String, Object> settings = new HashMap<>();
            settings.put(ProducerConfig.ACKS_CONFIG, "all");
            settings.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
            // Idempotence : au plus 5 envois en vol, l'ordre est conservé par partition
            settings.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
            // Kafka absent : échec en quelques secondes (le relais réessaiera) plutôt qu'un blocage d'une minute
            settings.putIfAbsent(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000);
            settings.putIfAbsent(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5_000);
            settings.putIfAbsent(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10_000);
            factory.updateConfigs(settings);
        };
    }

    @Bean
    public DefaultKafkaConsumerFactoryCustomizer cartatiConsumerSettings() {
        return factory -> {
            Map<String, Object> current = factory.getConfigurationProperties();
            Map<String, Object> settings = new HashMap<>();
            if (!current.containsKey(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG)) {
                settings.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            }
            settings.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
            factory.updateConfigs(settings);
        };
    }

    @Bean
    public CartatiTopics cartatiTopics(CartatiKafkaProperties properties) {
        return new CartatiTopics(properties);
    }

    /** Reprises puis DLT ; repris automatiquement par la fabrique de conteneurs de Spring Boot. */
    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    @ConditionalOnBean(KafkaTemplate.class)
    public DefaultErrorHandler cartatiKafkaErrorHandler(KafkaTemplate<Object, Object> template,
                                                        CartatiKafkaProperties properties) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(template,
                (record, error) -> {
                    log.error("Message de {} envoyé en lettre morte ({}.DLT) : {}", record.topic(), record.topic(),
                            error.getMessage());
                    return new TopicPartition(record.topic() + CartatiTopics.DLT_SUFFIX, record.partition());
                });
        CartatiKafkaProperties.Retry retry = properties.retry();
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer,
                new FixedBackOff(retry.backoff().toMillis(), retry.attempts()));
        handler.addNotRetryableExceptions(InvalidEventException.class);
        return handler;
    }

    /** Métriques de l'outbox (Prometheus) si Micrometer est présent (actuator). */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.binder.MeterBinder")
    static class OutboxMetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public OutboxMetrics outboxMetrics(JdbcTemplate jdbc, ObjectProvider<Clock> clock) {
            return new OutboxMetrics(jdbc, clock.getIfAvailable(Clock::systemUTC));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(JdbcTemplate.class)
    static class OutboxConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public OutboxWriter outboxWriter(JdbcTemplate jdbc, ObjectProvider<ObjectMapper> json,
                                         ObjectProvider<Clock> clock) {
            return new OutboxWriter(jdbc, json.getIfAvailable(ObjectMapper::new),
                    clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        @ConditionalOnMissingBean
        public ProcessedEvents processedEvents(JdbcTemplate jdbc, ObjectProvider<Clock> clock) {
            return new ProcessedEvents(jdbc, clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnBean({KafkaTemplate.class, TransactionTemplate.class})
        @ConditionalOnProperty(name = "cartati.kafka.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
        public OutboxRelay outboxRelay(JdbcTemplate jdbc, TransactionTemplate transactions,
                                       KafkaTemplate<String, String> kafka, CartatiKafkaProperties properties,
                                       ObjectProvider<Clock> clock,
                                       ObjectProvider<ObservationRegistry> observations) {
            return new OutboxRelay(jdbc, transactions, kafka, properties, clock.getIfAvailable(Clock::systemUTC),
                    observations.getIfAvailable(() -> ObservationRegistry.NOOP));
        }
    }
}
