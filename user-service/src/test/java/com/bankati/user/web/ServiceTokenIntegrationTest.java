package com.bankati.user.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Jetons de service (client credentials) : émis seulement aux services connus avec le bon secret. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ServiceTokenIntegrationTest {

    private static final String SECRET = "secret-de-test-acquereur-0123456789";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JwtDecoder jwtDecoder;

    private ResultActions token(String grantType, String clientId, String secret) throws Exception {
        return mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", grantType).param("client_id", clientId).param("client_secret", secret));
    }

    @Test
    void known_service_gets_a_short_lived_service_token() throws Exception {
        String body = token("client_credentials", "acquirer-service", SECRET)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.expires_in").value(300))
                .andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(body);

        // Validé avec les mêmes règles que tout jeton (signature, iss, aud, exp)
        Jwt jwt = jwtDecoder.decode(json.get("access_token").asText());
        assertThat(jwt.getSubject()).isEqualTo("acquirer-service");
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("SERVICE");
        assertThat(jwt.getClaimAsString("client_id")).isEqualTo("acquirer-service");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void wrong_secret_and_unknown_client_give_the_same_401() throws Exception {
        token("client_credentials", "acquirer-service", SECRET + "x")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CLIENT"));
        token("client_credentials", "pirate-service", SECRET)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CLIENT"));
    }

    @Test
    void client_with_a_too_short_secret_is_disabled() throws Exception {
        token("client_credentials", "switch-service", "court")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CLIENT"));
    }

    @Test
    void other_grant_types_are_refused() throws Exception {
        token("password", "acquirer-service", SECRET)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_GRANT_TYPE"));
    }

    @Test
    void service_token_gives_no_access_to_user_endpoints_reserved_to_admins() throws Exception {
        String serviceToken = objectMapper.readTree(token("client_credentials", "acquirer-service", SECRET)
                .andReturn().getResponse().getContentAsString()).get("access_token").asText();

        // Jeton valide (rôle SERVICE) mais ce n'est pas un utilisateur : pas de profil, pas de liste d'utilisateurs
        mvc.perform(get("/api/users").header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }
}
