package com.bankati.user.token;

import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.cartati.commons.security.CartatiJwt;
import com.cartati.commons.security.CartatiSecurityProperties;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/**
 * Clé de signature RS256.
 *
 * Pourquoi RS256 (asymétrique) et pas HS256 (secret partagé) : seul user-service détient la clé PRIVÉE et peut
 * signer. La gateway et les services des 3 équipes ne reçoivent que la clé PUBLIQUE (JWKS) : ils vérifient sans
 * pouvoir fabriquer de jeton. Avec HS256, chaque service qui vérifie pourrait aussi signer, et une fuite du secret
 * dans n'importe quel service compromettrait toute la plateforme.
 *
 * Le {@code kid} est l'empreinte (RFC 7638) de la clé : il change avec elle, ce qui permet une rotation
 * (les vérificateurs rechargent le JWKS quand ils voient un kid inconnu).
 */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class JwtConfig {

    private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);
    private static final int MIN_KEY_SIZE = 2048;

    @Bean
    RSAKey jwtSigningKey(JwtProperties properties) throws Exception {
        if (properties.privateKey().isBlank()) {
            // Plusieurs répliques auraient chacune leur clé : un jeton signé par l'une serait refusé ailleurs.
            log.warn("JWT_PRIVATE_KEY non défini : clé RSA éphémère générée (développement uniquement, "
                    + "jetons invalidés à chaque redémarrage, incompatible avec plusieurs répliques)");
            return new RSAKeyGenerator(MIN_KEY_SIZE)
                    .keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyIDFromThumbprint(true).generate();
        }
        RSAKey key = fromPkcs8(properties.privateKey());
        log.info("Clé de signature JWT chargée kid={}", key.getKeyID());
        return key;
    }

    @Bean
    JwtEncoder jwtEncoder(RSAKey jwtSigningKey) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwtSigningKey)));
    }

    /**
     * user-service vérifie ses propres jetons avec sa clé publique (pas d'appel HTTP à son propre JWKS), avec les
     * mêmes règles que tous les services (cartati-commons : RS256, exp, iss, aud). Remplace le décodeur par défaut.
     */
    @Bean
    JwtDecoder jwtDecoder(RSAKey jwtSigningKey, CartatiSecurityProperties securityProperties) throws JOSEException {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(jwtSigningKey.toRSAPublicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(CartatiJwt.validator(securityProperties.jwt()));
        return decoder;
    }

    /**
     * Lit une clé privée RSA PKCS#8 (PEM avec ses lignes BEGIN/END, ou base64 du DER sur une ligne, plus pratique
     * dans un fichier .env). La clé publique est recalculée à partir de la clé privée (module + exposant public).
     */
    static RSAKey fromPkcs8(String encoded) throws Exception {
        String base64 = encoded
                .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "")
                .replaceAll("\\\\n", "")
                .replaceAll("\\s", "");
        KeyFactory factory = KeyFactory.getInstance("RSA");
        RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) factory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        if (privateKey.getModulus().bitLength() < MIN_KEY_SIZE) {
            throw new IllegalStateException("Clé RSA trop courte : " + MIN_KEY_SIZE + " bits minimum");
        }
        RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
        return withThumbprint(new RSAKey.Builder(publicKey).privateKey(privateKey));
    }

    private static RSAKey withThumbprint(RSAKey.Builder builder) throws JOSEException {
        return builder.keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyIDFromThumbprint().build();
    }
}
