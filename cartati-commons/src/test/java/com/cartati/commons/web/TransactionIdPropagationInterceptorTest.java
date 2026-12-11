package com.cartati.commons.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class TransactionIdPropagationInterceptorTest {

    private final RestClient.Builder builder = RestClient.builder()
            .requestInterceptor(new TransactionIdPropagationInterceptor());
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final RestClient client = builder.build();

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void transaction_id_of_mdc_is_sent_downstream() {
        UUID tx = UUID.randomUUID();
        server.expect(requestTo("/issuer")).andExpect(header("X-Transaction-Id", tx.toString()))
                .andRespond(withSuccess());

        try (TransactionContext.Scope ignored = TransactionContext.open(tx)) {
            client.get().uri("/issuer").retrieve().toBodilessEntity();
        }
        server.verify();
    }

    @Test
    void no_header_without_transaction_in_context() {
        server.expect(requestTo("/issuer")).andExpect(headerDoesNotExist("X-Transaction-Id"))
                .andRespond(withSuccess());
        client.get().uri("/issuer").retrieve().toBodilessEntity();
        server.verify();
    }

    @Test
    void scope_restores_previous_value() {
        UUID outer = UUID.randomUUID();
        UUID inner = UUID.randomUUID();
        try (TransactionContext.Scope a = TransactionContext.open(outer)) {
            try (TransactionContext.Scope b = TransactionContext.open(inner)) {
                assertThat(TransactionContext.current()).contains(inner);
            }
            assertThat(TransactionContext.current()).contains(outer);
        }
        assertThat(TransactionContext.current()).isEmpty();
    }
}
