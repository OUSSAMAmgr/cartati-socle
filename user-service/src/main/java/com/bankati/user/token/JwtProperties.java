package com.bankati.user.token;

import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Paramètres des jetons (préfixe {@code cartati.jwt}).
 *
 * @param issuer          claim {@code iss}, vérifié par la gateway et par chaque service
 * @param audience        claim {@code aud}, vérifié lui aussi : un jeton d'un autre système est refusé
 * @param accessTokenTtl  durée de vie de l'access token (15 min : un jeton volé ne sert pas longtemps)
 * @param refreshTokenTtl durée de vie d'un refresh token (révocable, à usage unique)
 * @param privateKey      clé privée RSA PKCS#8, en PEM ou en base64 sur une ligne (variable JWT_PRIVATE_KEY).
 *                        Vide : clé éphémère générée au démarrage (développement seulement, voir JwtConfig).
 * @param serviceTokenTtl durée de vie d'un jeton de service (client credentials), redemandé automatiquement
 * @param serviceClients  services autorisés à obtenir un jeton : identifiant → secret (variables *_CLIENT_SECRET).
 *                        Un secret vide ou trop court désactive le client.
 */
@ConfigurationProperties("cartati.jwt")
public record JwtProperties(
        @DefaultValue("cartati-user-service") String issuer,
        @DefaultValue("cartati") String audience,
        @DefaultValue("15m") Duration accessTokenTtl,
        @DefaultValue("8h") Duration refreshTokenTtl,
        @DefaultValue("") String privateKey,
        @DefaultValue("5m") Duration serviceTokenTtl,
        @DefaultValue Map<String, String> serviceClients
) {
}
