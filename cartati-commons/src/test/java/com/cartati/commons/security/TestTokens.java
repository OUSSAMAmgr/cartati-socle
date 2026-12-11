package com.cartati.commons.security;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/** Fabrique de JWT de test signés comme ceux de user-service (RS256, iss, aud, roles). */
public final class TestTokens {

    private final KeyPair keyPair;

    public TestTokens() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            this.keyPair = generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Clé publique en base64 (X.509), pour {@code cartati.security.jwt.public-key}. */
    public String publicKeyBase64() {
        return Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    public RSAPublicKey publicKey() {
        return (RSAPublicKey) keyPair.getPublic();
    }

    public String user(UUID userId, String... roles) {
        return token(c -> c.subject(userId.toString()).claim("roles", List.of(roles)));
    }

    public String passwordChangeRequired(UUID userId) {
        return token(c -> c.subject(userId.toString()).claim("roles", List.of()).claim("pwd_change_required", true));
    }

    /** Jeton valide modifié par {@code customizer} (claims écrasables : iss, aud, exp...). */
    public String token(Consumer<JWTClaimsSet.Builder> customizer) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer("cartati-user-service")
                .audience("cartati")
                .subject(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(900)))
                .jwtID(UUID.randomUUID().toString())
                .claim("roles", List.of("CLIENT"));
        customizer.accept(claims);
        return sign(claims.build(), (RSAPrivateKey) keyPair.getPrivate());
    }

    /** Même jeton signé par une AUTRE clé (faussaire). */
    public static String forged(UUID userId, String... roles) {
        TestTokens other = new TestTokens();
        return other.user(userId, roles);
    }

    private static String sign(JWTClaimsSet claims, RSAPrivateKey key) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
