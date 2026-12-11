package com.cartati.commons.web;

import java.io.IOException;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * À ajouter aux {@code RestClient} sortants (A→B, B→C) : recopie le {@code transactionId} du MDC dans
 * l'en-tête {@code X-Transaction-Id}, sauf si l'appelant l'a déjà positionné.
 */
public class TransactionIdPropagationInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body,
                                        ClientHttpRequestExecution execution) throws IOException {
        if (!request.getHeaders().containsKey(TransactionContext.HEADER)) {
            TransactionContext.current()
                    .ifPresent(id -> request.getHeaders().set(TransactionContext.HEADER, id.toString()));
        }
        return execution.execute(request, body);
    }
}
