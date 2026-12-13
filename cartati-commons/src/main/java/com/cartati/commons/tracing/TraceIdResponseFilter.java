package com.cartati.commons.tracing;

import java.io.IOException;

import org.springframework.web.filter.OncePerRequestFilter;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Ajoute {@code X-Trace-Id} (traceId W3C du span serveur courant) à chaque réponse, avant que le contrôleur ou la
 * sécurité ne l'écrive : le front l'affiche dans un signalement d'incident et la console ouvre la trace Jaeger.
 * Placé juste après le filtre d'observation HTTP de Spring Boot (qui ouvre le span serveur) et avant Spring
 * Security, pour que les réponses 401/403 le portent aussi. La gateway transmet l'en-tête tel quel : le
 * traceId est le même de la gateway au service (contexte propagé par {@code traceparent}).
 */
public class TraceIdResponseFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Trace-Id";

    private final Tracer tracer;

    public TraceIdResponseFilter(Tracer tracer) {
        this.tracer = tracer;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Span span = tracer.currentSpan();
        if (span != null && !response.containsHeader(HEADER)) {
            response.setHeader(HEADER, span.context().traceId());
        }
        chain.doFilter(request, response);
    }
}
