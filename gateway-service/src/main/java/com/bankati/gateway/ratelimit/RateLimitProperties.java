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
        @DefaultValue({"100", "200", "1"}) Limit api,
        @DefaultValue({"5", "20", "1"}) Limit auth
) {

    /**
     * @param replenishRate jetons ajoutés par seconde (débit soutenu)
     * @param burstCapacity   taille du seau (rafale tolérée)
     * @param requestedTokens jetons consommés par requête (1 en production) ; plus grand dans les tests, il
     *                        ralentit la recharge sans descendre sous 1 jeton/s, donc rend les tests
     *                        indépendants de la vitesse de la machine
     */
    public record Limit(int replenishRate, int burstCapacity, @DefaultValue("1") int requestedTokens) {
    }
}
