package com.bankati.gateway.security;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * CORS de la gateway (préfixe {@code cartati.cors}). Le front servi par son propre Nginx appelle {@code /api} sur
 * la même origine et n'en a pas besoin ; CORS sert au développement ({@code ng serve} 4200, {@code ionic serve}
 * 8100) et à l'app Android Capacitor (origine {@code https://localhost}). Pas de cookie : le JWT voyage dans
 * {@code Authorization}, donc {@code allowCredentials} reste faux.
 *
 * @param allowedOrigins origines exactes autorisées (variable {@code CORS_ALLOWED_ORIGINS}, séparées par des virgules)
 */
@ConfigurationProperties("cartati.cors")
public record CorsProperties(
        @DefaultValue({"http://localhost:4200", "http://localhost:8100", "http://localhost", "https://localhost",
                "capacitor://localhost"}) List<String> allowedOrigins) {

    /** En-têtes que le front envoie (auth, idempotence, corrélation, session de paiement). */
    static final List<String> ALLOWED_HEADERS = List.of("Authorization", "Content-Type", "Accept", "Idempotency-Key",
            "X-Correlation-Id", "X-Transaction-Id", "X-Merchant-Key", "X-Checkout-Token");

    /** En-têtes de réponse lisibles par le front. */
    static final List<String> EXPOSED_HEADERS = List.of("Idempotent-Replayed", "X-Trace-Id", "X-Transaction-Id",
            "X-Correlation-Id", "Location", "Retry-After", "Content-Disposition");
}
