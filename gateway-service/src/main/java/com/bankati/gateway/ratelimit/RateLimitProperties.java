package com.bankati.gateway.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Limites de débit (préfixe {@code cartati.rate-limit}), seau à jetons dans Redis.
 *
 * @param enabled false : aucune limite (tests sans Redis)
 * @param api     requêtes authentifiées, par utilisateur / commerçant / service (claim sub)
 * @param auth    /api/auth/** (connexion, rafraîchissement, jeton de service), par adresse IP : freine la force brute
 */
@ConfigurationProperties("cartati.rate-limit")
public record RateLimitProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue({"100", "200"}) Limit api,
        @DefaultValue({"5", "20"}) Limit auth
) {

    /**
     * @param replenishRate jetons ajoutés par seconde (débit soutenu)
     * @param burstCapacity taille du seau (rafale tolérée)
     */
    public record Limit(int replenishRate, int burstCapacity) {
    }
}
