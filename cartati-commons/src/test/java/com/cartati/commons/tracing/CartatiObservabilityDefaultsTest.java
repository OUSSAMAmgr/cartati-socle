package com.cartati.commons.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class CartatiObservabilityDefaultsTest {

    private final CartatiObservabilityDefaults defaults = new CartatiObservabilityDefaults();

    @Test
    void every_payment_is_traced_and_transaction_id_is_baggage_by_default() {
        StandardEnvironment environment = new StandardEnvironment();
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("management.tracing.sampling.probability")).isEqualTo("1.0");
        assertThat(environment.getProperty("management.tracing.baggage.remote-fields")).isEqualTo("transactionId");
        assertThat(environment.getProperty("spring.kafka.listener.observation-enabled")).isEqualTo("true");
        assertThat(environment.getProperty("management.otlp.tracing.endpoint"))
                .as("pas d'export sans endpoint explicite").isNull();
    }

    @Test
    void service_configuration_wins_over_the_defaults() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("application",
                Map.of("management.tracing.sampling.probability", "0.2")));
        defaults.postProcessEnvironment(environment, new SpringApplication());
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("management.tracing.sampling.probability")).isEqualTo("0.2");
        assertThat(environment.getPropertySources().stream()
                .filter(source -> source.getName().equals(CartatiObservabilityDefaults.SOURCE_NAME))).hasSize(1);
    }
}
