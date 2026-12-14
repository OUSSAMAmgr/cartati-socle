package com.cartati.commons.security;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.firewall.HttpStatusRequestRejectedHandler;
import org.springframework.security.web.firewall.RequestRejectedHandler;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Resource Server JWT de tous les services CARTATI (servlet), activé dès qu'un service dépend de commons.
 *
 * <ul>
 *   <li>sans état (aucune session), CSRF désactivé (pas de cookie d'authentification) ;</li>
 *   <li>chaque requête exige un JWT RS256 valide (CartatiJwt.validator) ET au moins un rôle CARTATI ;
 *       un jeton de mot de passe provisoire (sans rôle) reçoit 403 PASSWORD_CHANGE_REQUIRED ;</li>
 *   <li>ouverts : santé, métriques (non publiées par Nginx), Swagger, et {@code cartati.security.public-paths} ;</li>
 *   <li>règles fines dans les contrôleurs : {@code @PreAuthorize("hasRole('MERCHANT')")} (method security active) ;</li>
 *   <li>l'identité vient du jeton ({@link CartatiPrincipal#current()}), jamais d'un en-tête X-User-Id.</li>
 * </ul>
 * Un service peut fournir son propre {@link JwtDecoder} ou {@link SecurityFilterChain} : celui-ci s'efface.
 */
@AutoConfiguration(before = {SecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class,
        OAuth2ResourceServerAutoConfiguration.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(SecurityFilterChain.class)
@ConditionalOnProperty(prefix = "cartati.security", name = "enabled", matchIfMissing = true)
@EnableConfigurationProperties(CartatiSecurityProperties.class)
@EnableMethodSecurity
public class CartatiSecurityAutoConfiguration {

    /** Santé (sondes Docker), métriques (Prometheus, réseau interne), documentation, page d'erreur. */
    static final List<String> ALWAYS_PUBLIC = List.of("/actuator/health", "/actuator/health/**", "/actuator/info",
            "/actuator/prometheus", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error");

    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    public JwtDecoder cartatiJwtDecoder(CartatiSecurityProperties properties) {
        return CartatiJwt.servletDecoder(properties.jwt());
    }

    @Bean
    public ProblemSecurityHandlers cartatiProblemSecurityHandlers(ObjectMapper objectMapper) {
        return new ProblemSecurityHandlers(objectMapper);
    }

    /**
     * Le pare-feu HTTP de Spring Security rejette les requêtes suspectes (saut de ligne dans un en-tête, « ../ »
     * encodé...) : 400 au lieu d'une 500 par défaut.
     */
    @Bean
    @ConditionalOnMissingBean(RequestRejectedHandler.class)
    public RequestRejectedHandler cartatiRequestRejectedHandler() {
        return new HttpStatusRequestRejectedHandler();
    }

    @Bean
    public SecurityProblemAdvice cartatiSecurityProblemAdvice() {
        return new SecurityProblemAdvice();
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    public SecurityFilterChain cartatiSecurityFilterChain(HttpSecurity http, CartatiSecurityProperties properties,
                                                          ProblemSecurityHandlers handlers) throws Exception {
        List<String> open = new ArrayList<>(ALWAYS_PUBLIC);
        open.addAll(properties.publicPaths());
        String[] anyRole = CartatiRoles.ALL.toArray(String[]::new);

        http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(open.toArray(String[]::new)).permitAll();
                    if (!properties.authenticatedPaths().isEmpty()) {
                        auth.requestMatchers(properties.authenticatedPaths().toArray(String[]::new)).authenticated();
                    }
                    auth.anyRequest().hasAnyRole(anyRole);
                })
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(CartatiJwt.authenticationConverter()))
                        .authenticationEntryPoint(handlers)
                        .accessDeniedHandler(handlers))
                .exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers));
        return http.build();
    }
}
