package com.cartati.commons.security;

import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

import com.cartati.commons.error.ProblemDetails;

/**
 * Règles de validation des JWT CARTATI, partagées par les services (servlet) et la gateway (réactive) :
 * une seule définition de ce qu'est un jeton valide.
 */
public final class CartatiJwt {

    public static final String ROLES_CLAIM = "roles";
    public static final String PASSWORD_CHANGE_CLAIM = "pwd_change_required";
    public static final String CLIENT_ID_CLAIM = "client_id";

    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String FORBIDDEN_OPERATION = "FORBIDDEN_OPERATION";
    public static final String PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";

    private CartatiJwt() {
    }

    /**
     * Signature RS256 (décodeur), puis : {@code exp} présent et non dépassé (tolérance clockSkew), {@code iss}
     * égal à user-service, {@code aud} contenant l'audience CARTATI.
     */
    public static OAuth2TokenValidator<Jwt> validator(CartatiSecurityProperties.Jwt properties) {
        String audience = properties.audience();
        return new DelegatingOAuth2TokenValidator<>(List.of(
                new JwtTimestampValidator(properties.clockSkew()),
                new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull),
                new JwtIssuerValidator(properties.issuer()),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                        aud -> aud != null && aud.contains(audience))));
    }

    /** Décodeur des services servlet : clé publique fixe si fournie, sinon JWKS de user-service (mis en cache). */
    public static NimbusJwtDecoder servletDecoder(CartatiSecurityProperties.Jwt properties) {
        NimbusJwtDecoder decoder = properties.publicKey().isBlank()
                ? NimbusJwtDecoder.withJwkSetUri(properties.jwkSetUri())
                        .jwsAlgorithm(SignatureAlgorithm.RS256).build()
                : NimbusJwtDecoder.withPublicKey(parsePublicKey(properties.publicKey()))
                        .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(validator(properties));
        return decoder;
    }

    /** {@code roles: ["MERCHANT"]} → autorité {@code ROLE_MERCHANT} ; le principal est le {@code sub}. */
    public static JwtAuthenticationConverter authenticationConverter() {
        JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName(ROLES_CLAIM);
        roles.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        converter.setPrincipalClaimName(JwtClaimNames.SUB);
        return converter;
    }

    /** Clé publique RSA X.509 (SubjectPublicKeyInfo), en PEM ou en base64 sur une ligne. */
    public static RSAPublicKey parsePublicKey(String encoded) {
        String base64 = encoded
                .replaceAll("-----(BEGIN|END) PUBLIC KEY-----", "")
                .replaceAll("\\\\n", "")
                .replaceAll("\\s", "");
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw new IllegalStateException("Clé publique RSA illisible (cartati.security.jwt.public-key)", e);
        }
    }

    /** 401 : jeton absent, mal signé, expiré, d'un autre émetteur ou d'une autre audience. */
    public static ProblemDetail unauthenticated() {
        return ProblemDetails.of(HttpStatus.UNAUTHORIZED, UNAUTHENTICATED, "Authentification requise");
    }

    /**
     * 403 : jeton valide mais rôle insuffisant. Cas particulier, jeton émis avec un mot de passe provisoire :
     * code PASSWORD_CHANGE_REQUIRED, pour que le front sache qu'il doit proposer le changement de mot de passe.
     */
    public static ProblemDetail forbidden(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt
                && Boolean.TRUE.equals(jwt.getClaimAsBoolean(PASSWORD_CHANGE_CLAIM))) {
            return ProblemDetails.of(HttpStatus.FORBIDDEN, PASSWORD_CHANGE_REQUIRED,
                    "Changement du mot de passe provisoire obligatoire");
        }
        return ProblemDetails.of(HttpStatus.FORBIDDEN, FORBIDDEN_OPERATION, "Opération non autorisée");
    }
}
