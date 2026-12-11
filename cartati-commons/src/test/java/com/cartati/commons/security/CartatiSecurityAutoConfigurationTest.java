package com.cartati.commons.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.cartati.commons.testapp.TestApplication;

/**
 * Un service qui dépend de cartati-commons est protégé sans configuration : JWT RS256 obligatoire, au moins un
 * rôle, erreurs 401/403 en ProblemDetail avec code stable, identité tirée du jeton et jamais d'un en-tête.
 */
@SpringBootTest(classes = TestApplication.class)
@AutoConfigureMockMvc
class CartatiSecurityAutoConfigurationTest {

    private static final TestTokens TOKENS = new TestTokens();
    private static final String TX = "3f2a9c1e-7b4d-4e8a-9c21-5d6e7f809a1b";

    @DynamicPropertySource
    static void publicKey(DynamicPropertyRegistry registry) {
        registry.add("cartati.security.jwt.public-key", TOKENS::publicKeyBase64);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JwtDecoder jwtDecoder;

    private ResultActions getWith(String path, String token) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + token));
    }

    @Test
    void request_without_token_is_401_problem_detail_with_transaction_id() throws Exception {
        mvc.perform(get("/secure/me").header("X-Transaction-Id", TX))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.transactionId").value(TX));
    }

    @Test
    void forged_x_user_id_header_alone_gives_nothing() throws Exception {
        mvc.perform(get("/secure/me").header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void identity_comes_from_the_token_not_from_x_user_id() throws Exception {
        UUID merchant = UUID.randomUUID();
        mvc.perform(get("/secure/me")
                        .header("Authorization", "Bearer " + TOKENS.user(merchant, "MERCHANT"))
                        .header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subject").value(merchant.toString()))
                .andExpect(jsonPath("$.roles[0]").value("MERCHANT"))
                .andExpect(jsonPath("$.service").value(false));
    }

    @Test
    void role_checked_by_pre_authorize() throws Exception {
        getWith("/secure/merchant", TOKENS.user(UUID.randomUUID(), "MERCHANT")).andExpect(status().isOk());

        // Refus levé DANS le contrôleur : 403 avec code, pas 500 par le GlobalExceptionHandler du service
        getWith("/secure/merchant", TOKENS.user(UUID.randomUUID(), "CLIENT"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_OPERATION"));
    }

    @Test
    void temporary_password_token_has_no_access_and_says_why() throws Exception {
        getWith("/secure/me", TOKENS.passwordChangeRequired(UUID.randomUUID()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
    }

    @Test
    void token_signed_by_another_key_is_rejected() throws Exception {
        getWith("/secure/me", TestTokens.forged(UUID.randomUUID(), "ADMIN"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void expired_token_is_rejected_beyond_the_clock_skew() throws Exception {
        Instant past = Instant.now().minusSeconds(120);
        String expired = TOKENS.token(c -> c.issueTime(Date.from(past.minusSeconds(900)))
                .expirationTime(Date.from(past)));

        getWith("/secure/me", expired).andExpect(status().isUnauthorized());
    }

    @Test
    void token_from_another_issuer_or_audience_is_rejected() throws Exception {
        getWith("/secure/me", TOKENS.token(c -> c.issuer("autre-systeme"))).andExpect(status().isUnauthorized());
        getWith("/secure/me", TOKENS.token(c -> c.audience("autre-api"))).andExpect(status().isUnauthorized());
    }

    @Test
    void token_without_expiration_is_rejected() throws Exception {
        getWith("/secure/me", TOKENS.token(c -> c.expirationTime(null))).andExpect(status().isUnauthorized());
    }

    @Test
    void unsigned_token_is_rejected() throws Exception {
        String unsigned = new com.nimbusds.jwt.PlainJWT(new com.nimbusds.jwt.JWTClaimsSet.Builder()
                .issuer("cartati-user-service").audience("cartati").subject(UUID.randomUUID().toString())
                .claim("roles", java.util.List.of("ADMIN"))
                .expirationTime(Date.from(Instant.now().plusSeconds(600))).build()).serialize();

        getWith("/secure/me", unsigned).andExpect(status().isUnauthorized());
    }

    @Test
    void service_token_is_recognised() throws Exception {
        getWith("/secure/me", TOKENS.token(c -> c.subject("acquirer-service").claim("roles", java.util.List.of("SERVICE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value(true));
    }

    @Test
    void health_stays_public_for_docker_probes() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().is(org.hamcrest.Matchers.not(401)));
    }

    @Test
    void decoder_is_the_cartati_one() {
        assertThat(jwtDecoder).isInstanceOf(org.springframework.security.oauth2.jwt.NimbusJwtDecoder.class);
    }
}
