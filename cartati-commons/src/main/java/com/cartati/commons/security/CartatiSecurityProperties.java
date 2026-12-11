package com.cartati.commons.security;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Validation des JWT (préfixe {@code cartati.security}).
 *
 * @param enabled            false : aucune configuration de sécurité CARTATI (déconseillé, tests ponctuels)
 * @param jwt                d'où viennent les clés et quels claims sont exigés
 * @param publicPaths        chemins ouverts sans jeton, en plus de la santé, des métriques et de Swagger
 * @param authenticatedPaths chemins qui exigent un jeton valide mais aucun rôle (ex. changement de mot de passe)
 */
@ConfigurationProperties("cartati.security")
public record CartatiSecurityProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue Jwt jwt,
        @DefaultValue List<String> publicPaths,
        @DefaultValue List<String> authenticatedPaths
) {

    /**
     * @param jwkSetUri  JWKS de user-service. Variable d'environnement : CARTATI_SECURITY_JWT_JWKSETURI.
     *                   Défaut : via la gateway de l'hôte (service lancé avec Maven) ;
     *                   dans Compose : http://user-service:8081/.well-known/jwks.json
     * @param publicKey  clé publique RSA fixe (X.509, PEM ou base64) à la place du JWKS : tests, démonstration hors ligne
     * @param issuer     valeur exigée du claim {@code iss}
     * @param audience   valeur exigée dans le claim {@code aud}
     * @param clockSkew  tolérance sur {@code exp} / {@code nbf} (horloges des conteneurs légèrement décalées)
     */
    public record Jwt(
            @DefaultValue("http://localhost:8080/.well-known/jwks.json") String jwkSetUri,
            @DefaultValue("") String publicKey,
            @DefaultValue("cartati-user-service") String issuer,
            @DefaultValue("cartati") String audience,
            @DefaultValue("30s") Duration clockSkew
    ) {
    }
}
