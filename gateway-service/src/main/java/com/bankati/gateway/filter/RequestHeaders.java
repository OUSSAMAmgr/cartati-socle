package com.bankati.gateway.filter;

import java.util.function.Consumer;

import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.web.server.ServerWebExchange;

/**
 * Réécrit les en-têtes de la requête transmise en aval sur une COPIE modifiable.
 *
 * Derrière Spring Security, {@code request.mutate().header(...)} échoue (UnsupportedOperationException) : les
 * en-têtes reçus sont en lecture seule et le builder les enveloppe sans les copier.
 */
public final class RequestHeaders {

    private RequestHeaders() {
    }

    public static ServerWebExchange rewrite(ServerWebExchange exchange, Consumer<HttpHeaders> changes) {
        HttpHeaders headers = new HttpHeaders();
        headers.addAll(exchange.getRequest().getHeaders());
        changes.accept(headers);
        ServerHttpRequest request = new ServerHttpRequestDecorator(exchange.getRequest()) {
            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };
        return exchange.mutate().request(request).build();
    }
}
