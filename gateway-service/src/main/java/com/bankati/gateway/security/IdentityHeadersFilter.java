package com.bankati.gateway.security;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.bankati.gateway.filter.RequestHeaders;
import com.cartati.commons.security.CartatiJwt;

import reactor.core.publisher.Mono;

/**
 * En-têtes d'identité transmis aux services.
 *
 * 1. SUPPRESSION de tout en-tête d'identité envoyé par le client ({@code X-User-*}, {@code X-Auth-*}) :
 *    un client ne peut pas se déclarer administrateur en ajoutant {@code X-User-Id}.
 * 2. PROPAGATION des claims du JWT validé : {@code X-User-Id} (sub) et {@code X-User-Roles} (rôles séparés par
 *    des virgules), utiles aux logs et aux traces. Les services ne s'y fient PAS pour autoriser : ils
 *    revalident le JWT, transmis tel quel dans {@code Authorization}.
 */
@Component
public class IdentityHeadersFilter implements GlobalFilter, Ordered {

    public static final String USER_ID = "X-User-Id";
    public static final String USER_ROLES = "X-User-Roles";
    private static final List<String> RESERVED_PREFIXES = List.of("x-user-", "x-auth-");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return exchange.getPrincipal()
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(p -> Optional.of(((JwtAuthenticationToken) p).getToken()))
                .defaultIfEmpty(Optional.empty())
                .flatMap(jwt -> chain.filter(RequestHeaders.rewrite(exchange, headers -> rewrite(headers, jwt))));
    }

    static void rewrite(HttpHeaders headers, Optional<Jwt> jwt) {
        List<String> forged = headers.keySet().stream()
                .filter(name -> RESERVED_PREFIXES.stream().anyMatch(name.toLowerCase(Locale.ROOT)::startsWith))
                .toList();
        forged.forEach(headers::remove);
        jwt.ifPresent(token -> {
            headers.set(USER_ID, token.getSubject());
            List<String> roles = token.getClaimAsStringList(CartatiJwt.ROLES_CLAIM);
            headers.set(USER_ROLES, roles == null ? "" : String.join(",", roles));
        });
    }

    /** Avant le routage (NettyRoutingFilter, priorité minimale) : les en-têtes sont réécrits avant l'envoi. */
    @Override
    public int getOrder() {
        return 0;
    }
}
