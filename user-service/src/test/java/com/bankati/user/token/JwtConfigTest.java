package com.bankati.user.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.RSAKey;

class JwtConfigTest {

    private static String base64Pkcs8(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        KeyPair pair = generator.generateKeyPair();
        return Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
    }

    @Test
    void one_line_base64_and_pem_give_the_same_key_and_kid() throws Exception {
        String base64 = base64Pkcs8(2048);
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + base64.replaceAll("(.{64})", "$1\n")
                + "\n-----END PRIVATE KEY-----\n";

        RSAKey fromBase64 = JwtConfig.fromPkcs8(base64);
        RSAKey fromPem = JwtConfig.fromPkcs8(pem);

        assertThat(fromBase64.getKeyID()).isNotBlank().isEqualTo(fromPem.getKeyID());
        assertThat(fromBase64.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(fromBase64.isPrivate()).isTrue();
    }

    @Test
    void pem_with_escaped_newlines_from_an_env_file_is_accepted() throws Exception {
        String base64 = base64Pkcs8(2048);
        String escaped = "-----BEGIN PRIVATE KEY-----\\n" + base64.substring(0, 100) + "\\n"
                + base64.substring(100) + "\\n-----END PRIVATE KEY-----";

        assertThat(JwtConfig.fromPkcs8(escaped).getKeyID()).isEqualTo(JwtConfig.fromPkcs8(base64).getKeyID());
    }

    @Test
    void key_shorter_than_2048_bits_is_refused() throws Exception {
        String weak = base64Pkcs8(1024);

        assertThatThrownBy(() -> JwtConfig.fromPkcs8(weak))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("2048");
    }

    @Test
    void public_jwk_never_contains_the_private_exponent() throws Exception {
        RSAKey key = JwtConfig.fromPkcs8(base64Pkcs8(2048));

        assertThat(key.toPublicJWK().toJSONObject()).containsKeys("kty", "n", "e", "kid").doesNotContainKeys("d", "p", "q");
    }
}
