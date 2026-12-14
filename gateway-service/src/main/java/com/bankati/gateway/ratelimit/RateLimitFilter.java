package com.bankati.gateway.ratelimit;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.cartati.commons.error.ProblemDetails;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import reactor.core.publisher.Mono;

/**
 * Limite de débit avant le routage.
 * <ul>
 *   <li>/api/auth/** et /api/acquirer/checkout/** (boutique publique) : clé = adresse IP du client (aucune
 *       identité JWT), seau « auth » strict ;</li>
 *   <li>le reste : clé = {@code sub} du JWT (utilisateur, commerçant ou service), seau « api ».</li>
 * </ul>
 * Dépassement : 429 ProblemDetail {@code RATE_LIMITED} + {@code Retry-After}, la requête n'atteint pas le service.
 * Redis indisponible : RedisRateLimiter laisse passer (on préfère servir sans limite que refuser tout le monde).
 */
@Component
public class RateLimitFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    static final String AUTH_PREFIX = "/api/auth/";
    static final String CHECKOUT_PREFIX = "/api/acquirer/checkout/";
    /** Posé par Nginx (proxy_set_header X-Real-IP $remote_addr) : écrase toute valeur envoyée par le client. */
    static final String REAL_IP = "X-Real-IP";

    private final RateLimitProperties properties;
    private final RedisRateLimiter apiLimiter;
    private final RedisRateLimiter authLimiter;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimitProperties properties,
                           @Qualifier("apiRateLimiter") RedisRateLimiter apiLimiter,
                           @Qualifier("authRateLimiter") RedisRateLimiter authLimiter,
                           ObjectMapper objectMapper) {
        this.properties = properties;
        this.apiLimiter = apiLimiter;
        this.authLimiter = authLimiter;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.enabled()) {
            return chain.filter(exchange);
        }
        String path = exchange.getRequest().getPath().value();
        boolean authEndpoint = path.startsWith(AUTH_PREFIX) || path.startsWith(CHECKOUT_PREFIX);
        RedisRateLimiter limiter = authEndpoint ? authLimiter : apiLimiter;

        return key(exchange, authEndpoint)
                .flatMap(key -> limiter.isAllowed(authEndpoint ? "auth" : "api", key))
                .flatMap(response -> {
                    response.getHeaders().forEach(exchange.getResponse().getHeaders()::set);
                    if (response.isAllowed()) {
                        return chain.filter(exchange);
                    }
                    log.warn("Limite de débit atteinte path={}", exchange.getRequest().getPath().value());
                    return tooManyRequests(exchange.getResponse());
                });
    }

    private Mono<String> key(ServerWebExchange exchange, boolean authEndpoint) {
        String ip = "ip:" + clientIp(exchange);
        if (authEndpoint) {
            return Mono.just("auth:" + ip);
        }
        return exchange.getPrincipal()
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(p -> "sub:" + ((JwtAuthenticationToken) p).getToken().getSubject())
                .defaultIfEmpty(ip);
    }

    static String clientIp(ServerWebExchange exchange) {
        String realIp = exchange.getRequest().getHeaders().getFirst(REAL_IP);
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return Optional.ofNullable(exchange.getRequest().getRemoteAddress())
                .map(InetSocketAddress::getAddress)
                .map(InetAddress::getHostAddress)
                .orElse("inconnue");
    }

    private Mono<Void> tooManyRequests(ServerHttpResponse response) {
        ProblemDetail problem = ProblemDetails.of(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                "Trop de requêtes : réessayez dans quelques secondes");
        byte[] body;
        try {
            body = objectMapper.writeValueAsBytes(problem);
        } catch (JsonProcessingException e) {
            return Mono.error(e);
        }
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        response.getHeaders().set("Retry-After", "1");
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }

    /** Après la réécriture des en-têtes d'identité, avant le routage. */
    @Override
    public int getOrder() {
        return 10;
    }
}
