package com.cartati.commons.security;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Identité d'un service pour ses appels sortants (préfixe {@code cartati.service-auth}).
 * Variables d'environnement : CARTATI_SERVICEAUTH_CLIENTID, CARTATI_SERVICEAUTH_CLIENTSECRET,
 * CARTATI_SERVICEAUTH_TOKENURI.
 *
 * @param clientId       identifiant déclaré dans user-service (ex. acquirer-service) ; vide : fonction inactive
 * @param clientSecret   secret correspondant (≥ 32 caractères), uniquement par variable d'environnement
 * @param tokenUri       endpoint client credentials de user-service
 * @param refreshBefore  le jeton est renouvelé quand il lui reste moins que cette durée
 * @param timeout        délai de connexion et de lecture vers user-service
 */
@ConfigurationProperties("cartati.service-auth")
public record ServiceAuthProperties(
        @DefaultValue("") String clientId,
        @DefaultValue("") String clientSecret,
        @DefaultValue("http://localhost:8080/api/auth/token") String tokenUri,
        @DefaultValue("30s") Duration refreshBefore,
        @DefaultValue("3s") Duration timeout
) {
}
