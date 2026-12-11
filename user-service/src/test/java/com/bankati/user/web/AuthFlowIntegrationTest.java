package com.bankati.user.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Parcours complet dans le service, authentifié par JWT :
 * connexion de l'administrateur initial, changement de mot de passe obligatoire,
 * création d'un agent, puis création d'un client par cet agent.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthFlowIntegrationTest {

    private static final String ADMIN_PHONE = "0600000000";
    private static final String ADMIN_INITIAL_PASSWORD = "Admin-Initial-2026";
    private static final String ADMIN_NEW_PASSWORD = "Admin-Nouveau-2026";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void full_onboarding_flow() throws Exception {
        // 1. Première connexion : jeton sans rôle, seul le changement de mot de passe est autorisé
        JsonNode firstLogin = login(ADMIN_PHONE, ADMIN_INITIAL_PASSWORD);
        assertThat(firstLogin.get("passwordChangeRequired").asBoolean()).isTrue();
        String restricted = firstLogin.get("accessToken").asText();

        mvc.perform(get("/api/users/me").header("Authorization", bearer(restricted)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        // 2. Changement de mot de passe avec ce jeton restreint
        changePassword(restricted, ADMIN_INITIAL_PASSWORD, ADMIN_NEW_PASSWORD);

        // 3. Nouvelle connexion : jeton avec le rôle ADMIN
        String admin = login(ADMIN_PHONE, ADMIN_NEW_PASSWORD).get("accessToken").asText();
        mvc.perform(get("/api/users/me").header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));

        // 4. L'administrateur crée un agent
        JsonNode agent = createUser(admin, "0612345678", "AGENT", "AA111111");
        String agentPhone = agent.get("user").get("phoneNumber").asText();
        String agentTempPassword = agent.get("temporaryPassword").asText();

        // 5. L'agent se connecte, change son mot de passe, se reconnecte, puis crée un client
        String agentRestricted = login(agentPhone, agentTempPassword).get("accessToken").asText();
        changePassword(agentRestricted, agentTempPassword, "Agent-Nouveau-2026");
        String agentToken = login(agentPhone, "Agent-Nouveau-2026").get("accessToken").asText();

        createUser(agentToken, "0698765432", "CLIENT", "BB222222");

        // 6. Un agent ne peut pas lister tous les utilisateurs (mauvais rôle → 403)
        mvc.perform(get("/api/users").header("Authorization", bearer(agentToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_OPERATION"));

        // 7. Un X-User-Id forgé (id de l'admin) est ignoré : l'agent reste un agent
        String adminId = firstLogin.get("userId").asText();
        mvc.perform(get("/api/users/me").header("Authorization", bearer(agentToken)).header("X-User-Id", adminId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("AGENT"));
    }

    @Test
    void wrong_password_is_rejected_with_a_stable_error_code() throws Exception {
        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber": "0600000000", "password": "mauvais"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void request_without_token_is_rejected() throws Exception {
        mvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void forged_x_user_id_without_token_is_rejected() throws Exception {
        mvc.perform(get("/api/users").header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(post("/api/auth/change-password").header("X-User-Id", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"a\",\"newPassword\":\"Nouveau-2026\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void garbage_bearer_token_is_rejected() throws Exception {
        mvc.perform(get("/api/users/me").header("Authorization", "Bearer pas.un.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void jwks_and_login_are_public() throws Exception {
        mvc.perform(get("/.well-known/jwks.json")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private JsonNode login(String phone, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber": "%s", "password": "%s"}
                                """.formatted(phone, password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void changePassword(String token, String current, String next) throws Exception {
        mvc.perform(post("/api/auth/change-password")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword": "%s", "newPassword": "%s"}
                                """.formatted(current, next)))
                .andExpect(status().isNoContent());
    }

    private JsonNode createUser(String token, String phone, String role, String nationalId) throws Exception {
        MvcResult result = mvc.perform(post("/api/users")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber": "%s", "firstName": "Test", "lastName": "CardFlow",
                                 "nationalId": "%s", "role": "%s"}
                                """.formatted(phone, nationalId, role)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
