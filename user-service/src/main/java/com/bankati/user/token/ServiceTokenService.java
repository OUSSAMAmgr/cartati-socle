package com.bankati.user.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.bankati.user.dto.ServiceTokenResponse;
import com.bankati.user.exception.InvalidClientException;
import com.bankati.user.exception.UnsupportedGrantTypeException;
import com.cartati.commons.security.CartatiJwt;
import com.cartati.commons.security.CartatiRoles;

/**
 * Jetons de service (OAuth 2.0 client credentials) pour les appels entre services : acquéreur → switch,
 * switch → émetteur, émetteur → token-service. Le jeton porte {@code sub} = identifiant du service,
 * {@code roles: ["SERVICE"]} et {@code client_id} ; il est validé partout comme un jeton utilisateur.
 *
 * Pas de base de données : les clients et leurs secrets viennent de l'environnement (cartati.jwt.service-clients).
 */
@Service
public class ServiceTokenService {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenService.class);

    public static final String CLIENT_CREDENTIALS = "client_credentials";
    static final int MIN_SECRET_LENGTH = 32;

    private final AccessTokenEncoder accessTokenEncoder;
    private final JwtProperties properties;
    /** Empreinte SHA-256 du secret de chaque client actif. */
    private final Map<String, byte[]> clients;

    public ServiceTokenService(AccessTokenEncoder accessTokenEncoder, JwtProperties properties) {
        this.accessTokenEncoder = accessTokenEncoder;
        this.properties = properties;
        properties.serviceClients().forEach((clientId, secret) -> {
            if (secret != null && !secret.isBlank() && secret.length() < MIN_SECRET_LENGTH) {
                log.warn("Secret du client {} trop court ({} caractères minimum) : client désactivé",
                        clientId, MIN_SECRET_LENGTH);
            }
        });
        this.clients = properties.serviceClients().entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue().length() >= MIN_SECRET_LENGTH)
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> sha256(e.getValue())));
        log.info("Clients de service actifs : {}", clients.keySet());
    }

    public ServiceTokenResponse issue(String grantType, String clientId, String clientSecret) {
        if (!CLIENT_CREDENTIALS.equals(grantType)) {
            throw new UnsupportedGrantTypeException();
        }
        byte[] expected = clients.get(clientId);
        // Comparaison en temps constant (MessageDigest.isEqual) : le temps de réponse ne révèle pas le secret
        if (expected == null || clientSecret == null || !MessageDigest.isEqual(expected, sha256(clientSecret))) {
            log.warn("Jeton de service refusé client={}", expected == null ? "inconnu" : clientId);
            throw new InvalidClientException();
        }

        Instant now = Instant.now();
        String token = accessTokenEncoder.encode(clientId, List.of(CartatiRoles.SERVICE),
                Map.of(CartatiJwt.CLIENT_ID_CLAIM, clientId), now, now.plus(properties.serviceTokenTtl()));
        log.info("Jeton de service émis client={}", clientId);
        return new ServiceTokenResponse(token, "Bearer", properties.serviceTokenTtl().toSeconds());
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
