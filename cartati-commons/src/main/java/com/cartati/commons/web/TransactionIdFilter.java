package com.cartati.commons.web;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.web.filter.OncePerRequestFilter;

import com.cartati.commons.tracing.TransactionTracing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Lit l'en-tête {@code X-Transaction-Id} (à défaut le baggage W3C {@code transactionId} de la trace), le place
 * dans le MDC pendant la requête, en tag du span serveur et en baggage des appels sortants, et le renvoie dans
 * la réponse. Une valeur qui n'est pas un UUID est ignorée (jamais recopiée dans les logs).
 * Enregistré automatiquement par {@code CartatiCommonsAutoConfiguration}.
 */
public class TransactionIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Optional<UUID> transactionId = TransactionContext.parse(request.getHeader(TransactionContext.HEADER))
                .or(TransactionTracing::fromBaggage);
        if (transactionId.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        response.setHeader(TransactionContext.HEADER, transactionId.get().toString());
        try (TransactionContext.Scope ignored = TransactionContext.open(transactionId.get())) {
            chain.doFilter(request, response);
        }
    }
}
