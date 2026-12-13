package com.cartati.commons.tracing;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

import io.micrometer.tracing.Tracer;

/**
 * Installe le {@link Tracer} de Spring Boot (pont OpenTelemetry) dans {@link TransactionTracing}, pour que
 * chaque {@code TransactionContext.open(...)} tague le span courant et propage le {@code transactionId} en
 * baggage. Les réglages par défaut (échantillonnage 100 %, baggage, observation Kafka, histogrammes) sont posés
 * par {@link CartatiObservabilityDefaults}.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryAutoConfiguration"})
@ConditionalOnClass(Tracer.class)
public class CartatiTracingAutoConfiguration {

    @Bean
    @ConditionalOnBean(Tracer.class)
    TransactionTracingInstaller cartatiTransactionTracingInstaller(Tracer tracer) {
        return new TransactionTracingInstaller(tracer);
    }

    /** Installé à la création du contexte, retiré à sa fermeture (tests : plusieurs contextes successifs). */
    static final class TransactionTracingInstaller implements DisposableBean {

        private final Tracer tracer;

        TransactionTracingInstaller(Tracer tracer) {
            this.tracer = tracer;
            TransactionTracing.install(tracer);
        }

        @Override
        public void destroy() {
            TransactionTracing.uninstall(tracer);
        }
    }
}
