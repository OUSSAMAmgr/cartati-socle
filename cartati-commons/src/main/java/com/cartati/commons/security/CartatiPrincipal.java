package com.cartati.commons.security;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Appelant de la requête en cours, tiré du JWT validé (jamais d'un en-tête comme X-User-Id).
 *
 * @param subject claim {@code sub} : UUID d'un utilisateur, ou identifiant d'un service (client credentials)
 * @param roles   rôles sans préfixe (MERCHANT, SERVICE...)
 */
public record CartatiPrincipal(String subject, Set<String> roles) {

    public static Optional<CartatiPrincipal> current() {
        return from(SecurityContextHolder.getContext().getAuthentication());
    }

    public static Optional<CartatiPrincipal> from(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            return Optional.empty();
        }
        Set<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring("ROLE_".length()))
                .collect(Collectors.toUnmodifiableSet());
        return Optional.of(new CartatiPrincipal(jwt.getSubject(), roles));
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    public boolean isService() {
        return hasRole(CartatiRoles.SERVICE);
    }

    /** Identifiant de l'utilisateur ; vide pour un service (sujet non UUID). */
    public Optional<UUID> userId() {
        try {
            return Optional.of(UUID.fromString(subject));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
