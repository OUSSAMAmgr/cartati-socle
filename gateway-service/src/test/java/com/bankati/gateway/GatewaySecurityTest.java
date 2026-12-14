package com.bankati.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * La gateway devant un faux service (MockWebServer) : on vérifie ce qui est refusé et ce qui est réellement
 * transmis en aval (en-têtes d'identité).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"eureka.client.enabled=false", "cartati.rate-limit.enabled=false"})
class GatewaySecurityTest {

    static final TestJwts TOKENS = new TestJwts();
    static final MockWebServer BACKEND = new MockWebServer();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        BACKEND.start();
        String backend = BACKEND.url("/").toString();
        registry.add("cartati.security.jwt.public-key", TOKENS::publicKeyBase64);
        registry.add("spring.cloud.gateway.routes[0].id", () -> "auth");
        registry.add("spring.cloud.gateway.routes[0].uri", () -> backend);
        registry.add("spring.cloud.gateway.routes[0].predicates[0]", () -> "Path=/api/auth/**");
        registry.add("spring.cloud.gateway.routes[1].id", () -> "users");
        registry.add("spring.cloud.gateway.routes[1].uri", () -> backend);
        registry.add("spring.cloud.gateway.routes[1].predicates[0]", () -> "Path=/api/users/**");
        registry.add("spring.cloud.gateway.routes[2].id", () -> "acquirer");
        registry.add("spring.cloud.gateway.routes[2].uri", () -> backend);
        registry.add("spring.cloud.gateway.routes[2].predicates[0]", () -> "Path=/api/acquirer/**");
    }

    @AfterAll
    static void stop() throws IOException {
        BACKEND.shutdown();
    }

    @Autowired
    private WebTestClient client;

    @BeforeEach
    void drainBackend() throws InterruptedException {
        while (BACKEND.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
            // requêtes d'un test précédent
        }
    }

    private RecordedRequest forwarded() throws InterruptedException {
        RecordedRequest request = BACKEND.takeRequest(5, TimeUnit.SECONDS);
        assertThat(request).as("requête transmise au service").isNotNull();
        return request;
    }

    private void backendAnswers200() {
        BACKEND.enqueue(new MockResponse().setResponseCode(200).setBody("{}")
                .addHeader("Content-Type", "application/json"));
    }

    @Test
    void request_without_token_is_401_and_never_reaches_the_service() throws InterruptedException {
        client.get().uri("/api/users/me").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals("WWW-Authenticate", "Bearer")
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");

        assertThat(BACKEND.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void forged_x_user_id_alone_is_401() {
        client.get().uri("/api/users").header("X-User-Id", UUID.randomUUID().toString()).exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void valid_token_is_forwarded_with_identity_headers_taken_from_the_token() throws InterruptedException {
        backendAnswers200();
        UUID merchant = UUID.randomUUID();
        String token = TOKENS.user(merchant, "MERCHANT");

        client.get().uri("/api/users/me")
                .header("Authorization", "Bearer " + token)
                .header("X-User-Id", UUID.randomUUID().toString())
                .header("X-User-Roles", "ADMIN")
                .header("X-Auth-Bypass", "true")
                .exchange()
                .expectStatus().isOk();

        RecordedRequest request = forwarded();
        assertThat(request.getHeaders().values("X-User-Id")).containsExactly(merchant.toString());
        assertThat(request.getHeaders().values("X-User-Roles")).containsExactly("MERCHANT");
        assertThat(request.getHeader("X-Auth-Bypass")).isNull();
        // Le jeton est transmis : le service le revalide (défense en profondeur)
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer " + token);
    }

    @Test
    void forged_identity_headers_are_stripped_on_public_routes_too() throws InterruptedException {
        backendAnswers200();

        client.post().uri("/api/auth/login")
                .header("X-User-Id", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange()
                .expectStatus().isOk();

        RecordedRequest request = forwarded();
        assertThat(request.getHeader("X-User-Id")).isNull();
        assertThat(request.getHeader("X-User-Roles")).isNull();
    }

    @Test
    void token_signed_by_another_key_is_401() {
        client.get().uri("/api/users/me")
                .header("Authorization", "Bearer " + TestJwts.forged(UUID.randomUUID(), "ADMIN"))
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void expired_token_is_401() {
        Instant past = Instant.now().minusSeconds(120);
        String expired = TOKENS.token(c -> c.issueTime(Date.from(past.minusSeconds(900)))
                .expirationTime(Date.from(past)));

        client.get().uri("/api/users/me").header("Authorization", "Bearer " + expired).exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void token_of_another_audience_is_401() {
        client.get().uri("/api/users/me")
                .header("Authorization", "Bearer " + TOKENS.token(c -> c.audience("autre-api")))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void temporary_password_token_only_opens_the_password_change() throws InterruptedException {
        String restricted = TOKENS.passwordChangeRequired(UUID.randomUUID());

        client.get().uri("/api/users/me").header("Authorization", "Bearer " + restricted).exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.code").isEqualTo("PASSWORD_CHANGE_REQUIRED");

        backendAnswers200();
        client.post().uri("/api/auth/change-password").header("Authorization", "Bearer " + restricted)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange()
                .expectStatus().isOk();
        assertThat(forwarded().getHeader("X-User-Roles")).isEmpty();
    }

    @Test
    void token_without_any_cartati_role_is_403() {
        client.get().uri("/api/users/me")
                .header("Authorization", "Bearer " + TOKENS.token(c -> c.claim("roles", List.of("INCONNU"))))
                .exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.code").isEqualTo("FORBIDDEN_OPERATION");
    }

    @Test
    void health_is_public() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @Test
    void checkout_session_routes_are_public() throws InterruptedException {
        backendAnswers200();
        client.post().uri("/api/acquirer/checkout/sessions").header("X-Merchant-Key", "pk_test")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isOk();
        assertThat(forwarded().getPath()).isEqualTo("/api/acquirer/checkout/sessions");

        // Le reste de l'API acquéreur exige toujours un JWT
        client.get().uri("/api/acquirer/payments").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void preflight_from_an_allowed_origin_is_answered_by_the_gateway_without_token() throws InterruptedException {
        client.options().uri("/api/issuer/cardholders/me")
                .header("Origin", "http://localhost:8100")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,idempotency-key,content-type")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", "http://localhost:8100")
                .expectHeader().value("Access-Control-Allow-Headers",
                        h -> assertThat(h.toLowerCase()).contains("authorization", "idempotency-key"));
        assertThat(BACKEND.takeRequest(200, TimeUnit.MILLISECONDS)).as("preflight jamais transmis").isNull();
    }

    @Test
    void preflight_from_the_switch_console_is_allowed() {
        client.options().uri("/api/switch/admin/fault-mode")
                .header("Origin", "http://localhost:4300")
                .header("Access-Control-Request-Method", "POST")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", "http://localhost:4300");
    }

    @Test
    void preflight_from_an_unknown_origin_is_403() {
        client.options().uri("/api/users/me")
                .header("Origin", "https://evil.example")
                .header("Access-Control-Request-Method", "GET")
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist("Access-Control-Allow-Origin");
    }

    @Test
    void cors_response_exposes_the_headers_the_front_reads() {
        backendAnswers200();
        client.get().uri("/api/users/me")
                .header("Authorization", "Bearer " + TOKENS.user(UUID.randomUUID(), "CLIENT"))
                .header("Origin", "http://localhost:4200")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", "http://localhost:4200")
                .expectHeader().value("Access-Control-Expose-Headers",
                        h -> assertThat(h).contains("X-Trace-Id", "Idempotent-Replayed", "Location"));
    }
}
