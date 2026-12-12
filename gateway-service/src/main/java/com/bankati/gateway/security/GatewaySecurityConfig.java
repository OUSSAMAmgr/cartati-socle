package com.bankati.gateway.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;

import com.cartati.commons.security.CartatiJwt;
import com.cartati.commons.security.CartatiRoles;
import com.cartati.commons.security.CartatiSecurityProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Première ligne de défense : la gateway refuse (401/403) toute requête sans JWT valide avant qu'elle n'atteigne
 * un service. Les services revalident le jeton (défense en profondeur) : un appel interne qui contourne la
 * gateway n'obtient rien de plus.
 *
 * Règles (les règles fines par rôle restent dans les services) :
 * <ul>
 *   <li>publics : connexion, rafraîchissement, déconnexion, jeton de service (client credentials), JWKS, santé,
 *       métriques (Nginx bloque /actuator) ;</li>
 *   <li>jeton valide sans rôle accepté : changement du mot de passe provisoire ;</li>
 *   <li>tout le reste : jeton valide ET au moins un rôle CARTATI.</li>
 * </ul>
 */
@Configuration
@EnableWebFluxSecurity
@EnableConfigurationProperties(CartatiSecurityProperties.class)
public class GatewaySecurityConfig {

    static final String[] PUBLIC_PATHS = {"/api/auth/login", "/api/auth/refresh", "/api/auth/logout",
            "/api/auth/token",
            "/.well-known/jwks.json", "/actuator/health", "/actuator/health/**", "/actuator/info",
            "/actuator/prometheus"};
    static final String[] TOKEN_ONLY_PATHS = {"/api/auth/change-password"};

    /**
     * Mêmes règles que les services (CartatiJwt.validator). Le JWKS est lu une fois puis gardé en mémoire ;
     * il n'est relu que si un jeton présente un {@code kid} inconnu (rotation de clé) : user-service peut
     * tomber sans que la gateway cesse de valider les jetons.
     */
    @Bean
    ReactiveJwtDecoder jwtDecoder(CartatiSecurityProperties properties) {
        CartatiSecurityProperties.Jwt jwt = properties.jwt();
        NimbusReactiveJwtDecoder decoder = jwt.publicKey().isBlank()
                ? NimbusReactiveJwtDecoder.withJwkSetUri(jwt.jwkSetUri())
                        .jwsAlgorithm(SignatureAlgorithm.RS256).build()
                : NimbusReactiveJwtDecoder.withPublicKey(CartatiJwt.parsePublicKey(jwt.publicKey()))
                        .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(CartatiJwt.validator(jwt));
        return decoder;
    }

    @Bean
    ReactiveProblemHandlers reactiveProblemHandlers(ObjectMapper objectMapper) {
        return new ReactiveProblemHandlers(objectMapper);
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ReactiveJwtDecoder jwtDecoder,
                                                  ReactiveProblemHandlers handlers) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                // Sans état : aucune session, le jeton est revérifié à chaque requête
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers(PUBLIC_PATHS).permitAll()
                        .pathMatchers(TOKEN_ONLY_PATHS).authenticated()
                        .anyExchange().hasAnyRole(CartatiRoles.ALL.toArray(String[]::new)))
                .oauth2ResourceServer(rs -> rs
                        .jwt(j -> j.jwtDecoder(jwtDecoder).jwtAuthenticationConverter(
                                new ReactiveJwtAuthenticationConverterAdapter(CartatiJwt.authenticationConverter())))
                        .authenticationEntryPoint(handlers)
                        .accessDeniedHandler(handlers))
                .exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers))
                .build();
    }
}
