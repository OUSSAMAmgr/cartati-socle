package com.cartati.commons.testapp;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClient;

import com.cartati.commons.error.BusinessException;
import com.cartati.commons.error.CartatiExceptionHandler;
import com.cartati.commons.security.CartatiPrincipal;
import com.cartati.commons.transaction.TransactionStatus;
import com.cartati.commons.web.TransactionContext;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** Application minimale qui utilise cartati-commons comme le ferait un service d'équipe. */
// Sans base : la DataSource des tests Kafka (pilote PostgreSQL sur le classpath de test) ne la concerne pas
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class TestApplication {

    public record PaymentRequest(@NotNull UUID transactionId, @NotNull @Positive Long amount) {
    }

    public record PaymentResponse(UUID transactionId, long amount, TransactionStatus status, Instant createdAt,
                                  String mdcTransactionId) {
    }

    static class CardBlockedException extends BusinessException {
        CardBlockedException() {
            super("CARTE_BLOQUEE", HttpStatus.UNPROCESSABLE_ENTITY, "Carte bloquée");
        }
    }

    @RestController
    static class TestController {

        private static final Logger log = LoggerFactory.getLogger(TestController.class);

        @PostMapping("/payments")
        PaymentResponse pay(@Valid @RequestBody PaymentRequest request) {
            log.info("Paiement reçu pan={} cvv={}", "4111111111111111", "123");
            return new PaymentResponse(request.transactionId(), request.amount(), TransactionStatus.EN_ATTENTE,
                    Instant.parse("2026-12-11T10:15:30Z"),
                    TransactionContext.current().map(UUID::toString).orElse(null));
        }

        @GetMapping("/blocked")
        void blocked() {
            throw new CardBlockedException();
        }

        @GetMapping("/transition/{from}/{to}")
        TransactionStatus transition(@PathVariable TransactionStatus from, @PathVariable TransactionStatus to) {
            return from.transitionTo(to);
        }

        @GetMapping("/boom")
        void boom() {
            throw new IllegalStateException("détail technique 4111111111111111");
        }
    }

    /** Endpoints protégés (tests de CartatiSecurityAutoConfiguration). */
    @RestController
    static class SecuredController {

        @GetMapping("/secure/me")
        Map<String, Object> me() {
            CartatiPrincipal principal = CartatiPrincipal.current().orElseThrow();
            return Map.of("subject", principal.subject(), "roles", principal.roles(),
                    "service", principal.isService());
        }

        @GetMapping("/secure/merchant")
        @PreAuthorize("hasRole('MERCHANT')")
        String merchantOnly() {
            return "ok";
        }
    }

    /** Traçage (TransactionTracingIntegrationTest) : un appel sortant, et un écho des en-têtes reçus. */
    @RestController
    static class TracingController {

        private final RestClient client;

        TracingController(RestClient.Builder builder) {
            this.client = builder.build();
        }

        @GetMapping("/trace/outbound")
        Map<?, ?> outbound(@RequestParam String target) {
            return client.get().uri(target).retrieve().body(Map.class);
        }

        /** Comme un contrôleur d'équipe : transactionId connu seulement dans le contrôleur (pas d'en-tête). */
        @GetMapping("/trace/opened/{transactionId}")
        String opened(@PathVariable UUID transactionId) {
            try (TransactionContext.Scope ignored = TransactionContext.open(transactionId)) {
                return "ok";
            }
        }

        @GetMapping("/trace/echo")
        Map<String, String> echo(@RequestHeader HttpHeaders headers) {
            Map<String, String> received = new java.util.HashMap<>();
            for (String name : List.of("traceparent", "baggage", "transactionId")) {
                String value = headers.getFirst(name);
                if (value != null) {
                    received.put(name, value);
                }
            }
            return received;
        }
    }

    @RestControllerAdvice
    static class GlobalExceptionHandler extends CartatiExceptionHandler {
    }
}
