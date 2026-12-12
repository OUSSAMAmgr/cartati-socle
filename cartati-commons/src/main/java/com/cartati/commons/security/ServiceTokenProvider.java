package com.cartati.commons.security;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Jeton de service (client credentials) mis en cache jusqu'à peu avant son expiration : un appel sortant ne coûte
 * pas un aller-retour vers user-service. Le renouvellement est fait par un seul thread à la fois (double
 * vérification) : 200 appels simultanés au moment de l'expiration ne produisent qu'une demande de jeton.
 */
public class ServiceTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenProvider.class);

    private final ServiceAuthProperties properties;
    private final RestClient restClient;
    private final Clock clock;

    private volatile CachedToken cached;

    public ServiceTokenProvider(ServiceAuthProperties properties, RestClient.Builder builder, Clock clock) {
        if (properties.clientId().isBlank() || properties.clientSecret().isBlank()) {
            throw new IllegalStateException("cartati.service-auth.client-id et client-secret sont obligatoires");
        }
        this.properties = properties;
        this.clock = clock;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.timeout());
        requestFactory.setReadTimeout(properties.timeout());
        this.restClient = builder.requestFactory(requestFactory).build();
    }

    /** Pour les tests : le RestClient est fourni tel quel (MockRestServiceServer). */
    ServiceTokenProvider(ServiceAuthProperties properties, RestClient restClient, Clock clock) {
        this.properties = properties;
        this.restClient = restClient;
        this.clock = clock;
    }

    public String token() {
        CachedToken current = cached;
        if (current != null && current.isFresh(clock.instant())) {
            return current.value();
        }
        synchronized (this) {
            current = cached;
            if (current == null || !current.isFresh(clock.instant())) {
                cached = current = fetch();
            }
            return current.value();
        }
    }

    /** Oublie le jeton (ex. le service appelé a répondu 401 après une rotation de clé). */
    public void invalidate() {
        cached = null;
    }

    private CachedToken fetch() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        try {
            Map<String, Object> response = restClient.post()
                    .uri(properties.tokenUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (response == null || !(response.get("access_token") instanceof String token)) {
                throw new ServiceAuthenticationException("Réponse de jeton de service invalide", null);
            }
            long expiresIn = response.get("expires_in") instanceof Number n ? n.longValue() : 60;
            Instant refreshAt = clock.instant().plusSeconds(expiresIn).minus(properties.refreshBefore());
            log.info("Jeton de service obtenu client={} validité={}s", properties.clientId(), expiresIn);
            return new CachedToken(token, refreshAt);
        } catch (RestClientException e) {
            throw new ServiceAuthenticationException("Jeton de service indisponible (" + properties.tokenUri() + ")", e);
        }
    }

    private record CachedToken(String value, Instant refreshAt) {
        boolean isFresh(Instant now) {
            return now.isBefore(refreshAt);
        }
    }

    /** Impossible d'obtenir un jeton : l'appel sortant échoue (compté comme une erreur par le CircuitBreaker). */
    public static class ServiceAuthenticationException extends RuntimeException {
        public ServiceAuthenticationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
