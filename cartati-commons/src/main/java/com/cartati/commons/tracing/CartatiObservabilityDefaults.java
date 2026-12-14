package com.cartati.commons.tracing;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Valeurs par défaut d'observabilité communes à tous les services (priorité la plus basse : un
 * {@code application.yml} ou une variable d'environnement les remplace).
 * <ul>
 *   <li>tous les paiements sont tracés (échantillonnage 1.0 au lieu de 0.1) ;</li>
 *   <li>{@code transactionId} propagé en baggage (en-têtes {@code baggage} W3C et {@code transactionId}) ; le tag
 *       de span est posé par {@code TransactionContext.open} ;</li>
 *   <li>spans Kafka (production et consommation) : la trace suit l'outbox jusqu'au consommateur ;</li>
 *   <li>histogrammes de latence HTTP (p95/p99 dans Grafana) et tag {@code application} sur chaque métrique.</li>
 * </ul>
 * L'export vers Jaeger reste désactivé tant que {@code management.otlp.tracing.endpoint} n'est pas renseigné
 * (Compose : {@code MANAGEMENT_OTLP_TRACING_ENDPOINT=http://jaeger:4318/v1/traces}) : les tests n'envoient rien.
 */
public class CartatiObservabilityDefaults implements EnvironmentPostProcessor, Ordered {

    static final String SOURCE_NAME = "cartatiObservabilityDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(SOURCE_NAME)) {
            return;
        }
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("management.tracing.sampling.probability", "1.0");
        defaults.put("management.tracing.baggage.remote-fields", TransactionTracing.KEY);
        defaults.put("spring.kafka.template.observation-enabled", "true");
        defaults.put("spring.kafka.listener.observation-enabled", "true");
        defaults.put("management.metrics.distribution.percentiles-histogram.http.server.requests", "true");
        defaults.put("management.metrics.distribution.percentiles-histogram.http.client.requests", "true");
        defaults.put("management.metrics.tags.application", "${spring.application.name:-}");
        environment.getPropertySources().addLast(new MapPropertySource(SOURCE_NAME, defaults));
    }

    /** Après le chargement des fichiers de configuration (ConfigDataEnvironmentPostProcessor). */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
