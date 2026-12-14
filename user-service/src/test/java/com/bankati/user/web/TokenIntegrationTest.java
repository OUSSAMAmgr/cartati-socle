package com.bankati.user.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;
import com.bankati.user.dto.LoginResponse;
import com.bankati.user.repository.UserRepository;
import com.bankati.user.security.AuthenticatedUser;
import com.bankati.user.service.UserService;
import com.bankati.user.token.TokenService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

/**
 * Émission des jetons de bout en bout : un access token émis par login se vérifie avec la seule clé publique
 * publiée dans /.well-known/jwks.json (comme le feront la gateway et les services), et les refresh tokens sont
 * à usage unique, révocables, et détectent la réutilisation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TokenIntegrationTest {

    private static final String PASSWORD = "Bon-Mot-De-Passe-2026";
    private static final AtomicLong PHONE_SEQ = new AtomicLong(710_000_000L);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private UserService userService;
    @Autowired
    private TokenService tokenService;

    @Test
    void access_token_is_rs256_and_verifiable_with_the_published_public_key_only() throws Exception {
        User merchant = newUser(Role.MERCHANT, false);

        LoginResponse session = login(merchant.getPhoneNumber());
        Jwt jwt = decoderFromJwks().decode(session.accessToken());

        assertThat(jwt.getHeaders()).containsEntry("alg", "RS256").containsEntry("kid", publishedKey().getKeyID());
        assertThat(jwt.getSubject()).isEqualTo(merchant.getId().toString());
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("cartati-user-service");
        assertThat(jwt.getAudience()).containsExactly("cartati");
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("MERCHANT");
        assertThat(jwt.getId()).isNotBlank();
        assertThat(jwt.hasClaim("pwd_change_required")).isFalse();
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
        assertThat(session.expiresIn()).isEqualTo(900);
        assertThat(session.tokenType()).isEqualTo("Bearer");
        assertThat(session.refreshToken()).hasSizeGreaterThanOrEqualTo(43);
    }

    @Test
    void jwks_publishes_only_public_parameters_and_is_cacheable() throws Exception {
        mvc.perform(get("/.well-known/jwks.json"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
                .andExpect(jsonPath("$.keys[0].alg").value("RS256"))
                .andExpect(jsonPath("$.keys[0].use").value("sig"))
                .andExpect(jsonPath("$.keys[0].kid").exists())
                .andExpect(jsonPath("$.keys[0].n").exists())
                .andExpect(jsonPath("$.keys[0].d").doesNotExist())
                .andExpect(jsonPath("$.keys[0].p").doesNotExist());
    }

    @Test
    void temporary_password_token_carries_no_role_until_the_password_is_changed() throws Exception {
        User agent = newUser(Role.AGENT, true);

        LoginResponse first = login(agent.getPhoneNumber());
        Jwt restricted = decoderFromJwks().decode(first.accessToken());
        assertThat(first.passwordChangeRequired()).isTrue();
        assertThat(restricted.getClaimAsStringList("roles")).isEmpty();
        assertThat(restricted.getClaimAsBoolean("pwd_change_required")).isTrue();

        mvc.perform(post("/api/auth/change-password").header("Authorization", "Bearer " + first.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword": "%s", "newPassword": "Agent-Nouveau-2026"}
                                """.formatted(PASSWORD)))
                .andExpect(status().isNoContent());

        // Le rafraîchissement relit l'utilisateur en base : le nouveau jeton porte le rôle
        LoginResponse refreshed = refresh(first.refreshToken()).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString().transform(this::read);
        Jwt full = decoderFromJwks().decode(refreshed.accessToken());
        assertThat(full.getClaimAsStringList("roles")).containsExactly("AGENT");
        assertThat(full.hasClaim("pwd_change_required")).isFalse();
    }

    @Test
    void refresh_rotates_the_token_and_reuse_of_an_old_one_revokes_every_session() throws Exception {
        User client = newUser(Role.CLIENT, false);
        LoginResponse first = login(client.getPhoneNumber());

        LoginResponse second = read(refresh(first.refreshToken()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
        assertThat(second.accessToken()).isNotEqualTo(first.accessToken());

        // Rejeu de l'ancien jeton (volé ?) : refusé, et le jeton légitime le plus récent est révoqué aussi
        refresh(first.refreshToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        refresh(second.refreshToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void unknown_refresh_token_is_rejected() throws Exception {
        refresh("inconnu-" + UUID.randomUUID())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void logout_revokes_the_refresh_token() throws Exception {
        User client = newUser(Role.CLIENT, false);
        LoginResponse session = login(client.getPhoneNumber());

        mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + session.refreshToken() + "\"}"))
                .andExpect(status().isNoContent());

        refresh(session.refreshToken()).andExpect(status().isUnauthorized());
    }

    @Test
    void blocking_a_user_ends_its_sessions() throws Exception {
        User client = newUser(Role.CLIENT, false);
        User admin = newUser(Role.ADMIN, false);
        LoginResponse session = login(client.getPhoneNumber());
        mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isOk());

        userService.block(client.getId(), new AuthenticatedUser(admin.getId(), Role.ADMIN));

        // user-service relit le compte en base : l'access token encore valide est refusé tout de suite ici
        mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_BLOCKED"));

        refresh(session.refreshToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void account_locked_after_failed_logins_cannot_refresh() throws Exception {
        User client = newUser(Role.CLIENT, false);
        LoginResponse session = login(client.getPhoneNumber());
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"phoneNumber\":\"" + client.getPhoneNumber() + "\",\"password\":\"mauvais\"}"));
        }

        refresh(session.refreshToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_BLOCKED"));
    }

    @Test
    void ten_concurrent_refreshes_of_the_same_token_give_exactly_one_new_session() throws Exception {
        User client = newUser(Role.CLIENT, false);
        String refreshToken = login(client.getPhoneNumber()).refreshToken();
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        tokenService.refresh(refreshToken);
                        return true;
                    } catch (RuntimeException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int successes = 0;
            for (Future<Boolean> result : results) {
                successes += result.get(30, TimeUnit.SECONDS) ? 1 : 0;
            }
            assertThat(successes).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private RSAKey publishedKey() throws Exception {
        String json = mvc.perform(get("/.well-known/jwks.json")).andReturn().getResponse().getContentAsString();
        return JWKSet.parse(json).getKeys().get(0).toRSAKey();
    }

    /** Vérification comme chez un service tiers : uniquement avec la clé publique du JWKS. */
    private NimbusJwtDecoder decoderFromJwks() throws Exception {
        return NimbusJwtDecoder.withPublicKey(publishedKey().toRSAPublicKey()).build();
    }

    private User newUser(Role role, boolean temporaryPassword) {
        String phone = "0" + PHONE_SEQ.incrementAndGet();
        User user = User.create(phone, "Test", "Jeton", null, "CIN" + phone, role,
                passwordEncoder.encode(PASSWORD), null);
        if (!temporaryPassword) {
            user.changePassword(passwordEncoder.encode(PASSWORD));
        }
        return userRepository.save(user);
    }

    private LoginResponse login(String phone) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"" + phone + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return read(body);
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"));
    }

    private LoginResponse read(String json) {
        try {
            return objectMapper.readValue(json, LoginResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
