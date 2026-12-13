package com.cartati.commons.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

import com.cartati.commons.testapp.TestApplication;
import com.cartati.commons.web.TransactionContext;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

/**
 * Le transactionId reçu en en-tête est posé en tag du span serveur et part en baggage W3C sur l'appel sortant ;
 * le service suivant (ici le même, sur /trace/echo) tague à son tour son span à partir du baggage, sans
 * X-Transaction-Id : on retrouve tout le parcours dans Jaeger par le tag transactionId.
 */
@SpringBootTest(classes = TestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "cartati.security.public-paths=/trace/**")
@AutoConfigureObservability(metrics = false)
@Import(TransactionTracingIntegrationTest.InMemorySpans.class)
class TransactionTracingIntegrationTest {

    private static final AttributeKey<String> TX_TAG = AttributeKey.stringKey(TransactionTracing.KEY);

    @TestConfiguration
    static class InMemorySpans {

        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }

        @Bean
        SpanProcessor inMemorySpanProcessor(InMemorySpanExporter exporter) {
            return SimpleSpanProcessor.create(exporter);
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private InMemorySpanExporter spans;

    @Test
    void transaction_id_is_a_span_tag_and_travels_as_baggage_to_the_next_service() {
        String tx = UUID.randomUUID().toString();
        String base = "http://localhost:" + port;

        Map<String, String> received = RestClient.create().get()
                .uri(base + "/trace/outbound?target={t}", base + "/trace/echo")
                .header(TransactionContext.HEADER, tx)
                .retrieve().body(new ParameterizedTypeReference<>() { });

        assertThat(received).containsKey("traceparent");
        assertThat(received.get("baggage")).contains(TransactionTracing.KEY + "=" + tx);
        String traceId = traceIdOf(received.get("traceparent"));

        // Une seule trace : span serveur /outbound → span client → span serveur /echo, les deux serveurs tagués
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(spansOf(traceId, SpanKind.SERVER)).hasSize(2));
        assertThat(spansOf(traceId, SpanKind.SERVER))
                .allSatisfy(span -> assertThat(span.getAttributes().get(TX_TAG)).isEqualTo(tx));
        assertThat(spansOf(traceId, SpanKind.CLIENT)).hasSize(1);
    }

    @Test
    void transaction_id_known_only_in_the_controller_tags_the_http_server_span() {
        String tx = UUID.randomUUID().toString();
        String traceId = UUID.randomUUID().toString().replace("-", "");

        RestClient.create().get().uri("http://localhost:" + port + "/trace/opened/" + tx)
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .retrieve().toBodilessEntity();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(spansOf(traceId, SpanKind.SERVER)).hasSize(1));
        assertThat(spansOf(traceId, SpanKind.SERVER).get(0).getAttributes().get(TX_TAG)).isEqualTo(tx);
    }

    @Test
    void request_without_transaction_id_is_traced_without_tag_or_baggage() {
        String base = "http://localhost:" + port;

        Map<String, String> received = RestClient.create().get()
                .uri(base + "/trace/outbound?target={t}", base + "/trace/echo")
                .retrieve().body(new ParameterizedTypeReference<>() { });

        assertThat(received).containsKey("traceparent").doesNotContainKey("baggage");
        String traceId = traceIdOf(received.get("traceparent"));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(spansOf(traceId, SpanKind.SERVER)).hasSize(2));
        assertThat(spansOf(traceId, SpanKind.SERVER))
                .allSatisfy(span -> assertThat(span.getAttributes().get(TX_TAG)).isNull());
    }

    @Test
    void response_carries_the_trace_id_of_the_server_span() {
        String traceId = UUID.randomUUID().toString().replace("-", "");

        org.springframework.http.ResponseEntity<Void> response = RestClient.create().get()
                .uri("http://localhost:" + port + "/trace/opened/" + UUID.randomUUID())
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .retrieve().toBodilessEntity();

        assertThat(response.getHeaders().getFirst(TraceIdResponseFilter.HEADER)).isEqualTo(traceId);
    }

    @Test
    void rejected_request_still_carries_a_trace_id() {
        org.springframework.http.ResponseEntity<Void> response = RestClient.create().get()
                .uri("http://localhost:" + port + "/protected/anything")
                .exchange((request, res) -> org.springframework.http.ResponseEntity.status(res.getStatusCode())
                        .headers(res.getHeaders()).build());

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getHeaders().getFirst(TraceIdResponseFilter.HEADER)).matches("[0-9a-f]{32}");
    }

    @Test
    void scope_closes_the_baggage_and_restores_the_mdc() {
        UUID tx = UUID.randomUUID();
        try (TransactionContext.Scope ignored = TransactionContext.open(tx)) {
            assertThat(TransactionContext.current()).contains(tx);
        }
        assertThat(TransactionContext.current()).isEmpty();
    }

    @Autowired
    private io.micrometer.tracing.Tracer tracer;

    @Test
    void propagating_executor_keeps_the_trace_and_the_baggage_in_the_task() throws Exception {
        UUID tx = UUID.randomUUID();
        java.util.concurrent.ExecutorService executor =
                TracingExecutors.propagating(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        io.micrometer.tracing.Span parent = tracer.nextSpan().name("parent").start();
        try (io.micrometer.tracing.Tracer.SpanInScope ignored = tracer.withSpan(parent);
             TransactionContext.Scope scope = TransactionContext.open(tx)) {
            String[] seen = executor.submit(() -> new String[] {
                    tracer.currentSpan() == null ? null : tracer.currentSpan().context().traceId(),
                    TransactionTracing.fromBaggage().map(UUID::toString).orElse(null)}).get();
            assertThat(seen[0]).isEqualTo(parent.context().traceId());
            assertThat(seen[1]).isEqualTo(tx.toString());
        } finally {
            parent.end();
            executor.shutdownNow();
        }
    }

    /** traceparent W3C : 00-<traceId>-<spanId>-<flags>. */
    private static String traceIdOf(String traceparent) {
        return traceparent.split("-")[1];
    }

    /** Spans terminés d'une trace (ceux d'un test précédent peuvent finir après coup : on filtre par trace). */
    private List<SpanData> spansOf(String traceId, SpanKind kind) {
        return spans.getFinishedSpanItems().stream()
                .filter(span -> span.getTraceId().equals(traceId) && span.getKind() == kind)
                .toList();
    }
}
