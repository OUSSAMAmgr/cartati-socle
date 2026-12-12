package com.bankati.user.token;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

import com.cartati.commons.security.CartatiJwt;
import com.nimbusds.jose.jwk.RSAKey;

/** Signe un access token RS256 avec les claims communs (iss, aud, sub, iat, exp, jti, roles). */
@Component
public class AccessTokenEncoder {

    private final JwtEncoder jwtEncoder;
    private final String keyId;
    private final JwtProperties properties;

    public AccessTokenEncoder(JwtEncoder jwtEncoder, RSAKey jwtSigningKey, JwtProperties properties) {
        this.jwtEncoder = jwtEncoder;
        this.keyId = jwtSigningKey.getKeyID();
        this.properties = properties;
    }

    public String encode(String subject, List<String> roles, Map<String, Object> extraClaims, Instant issuedAt,
                         Instant expiresAt) {
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(properties.audience()))
                .subject(subject)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(CartatiJwt.ROLES_CLAIM, roles);
        extraClaims.forEach(claims::claim);
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }
}
