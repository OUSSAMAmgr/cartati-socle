package com.bankati.gateway;

import java.io.IOException;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * Rate limiting contre un vrai Redis (Testcontainers, même image que l'environnement commun).
 * Seaux minuscules pour le test : 3 requêtes de rafale par utilisateur, 2 par IP sur /api/auth/**.
 * Chaque requête coûte 100 jetons et le seau en regagne 1 par seconde : il faut 100 s pour retrouver une
 * requête, donc une machine lente (CI) ne recharge jamais le seau pendant le test. Le passage du temps est
 * simulé en reculant l'horodatage du seau dans Redis, jamais par une attente.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "cartati.rate-limit.api.replenish-rate=1", "cartati.rate-limit.api.burst-capacity=300",
        "cartati.rate-limit.api.requested-tokens=100",
        "cartati.rate-limit.auth.replenish-rate=1", "cartati.rate-limit.auth.burst-capacity=200",
        "cartati.rate-limit.auth.requested-tokens=100"})
@Testcontainers(disabledWithoutDocker = true)
class GatewayRateLimitTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withExposedPorts(6379);

    static final TestJwts TOKENS = new TestJwts();
    static final MockWebServer BACKEND = new MockWebServer();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        BACKEND.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("{}");
            }
        });
        BACKEND.start();
        String backend = BACKEND.url("/").toString();
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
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

    private WebTestClient.ResponseSpec getAs(String token) {
        return client.get().uri("/api/users/me").header("Authorization", "Bearer " + token).exchange();
    }

    @Test
    void burst_beyond_the_bucket_is_429_problem_detail() {
        String token = TOKENS.user(UUID.randomUUID(), "MERCHANT");
        for (int i = 0; i < 3; i++) {
            getAs(token).expectStatus().isOk().expectHeader().exists("X-RateLimit-Remaining");
        }

        getAs(token).expectStatus().isEqualTo(429)
                .expectHeader().valueEquals("Retry-After", "1")
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
    }

    @Test
    void each_user_has_its_own_bucket() {
        String greedy = TOKENS.user(UUID.randomUUID(), "MERCHANT");
        for (int i = 0; i < 4; i++) {
            getAs(greedy);
        }
        getAs(greedy).expectStatus().isEqualTo(429);

        // Un autre commerçant n'est pas pénalisé par la rafale du premier
        getAs(TOKENS.user(UUID.randomUUID(), "MERCHANT")).expectStatus().isOk();
    }

    @Test
    void bucket_refills_over_time() throws Exception {
        UUID userId = UUID.randomUUID();
        String token = TOKENS.user(userId, "CLIENT");
        for (int i = 0; i < 4; i++) {
            getAs(token);
        }
        getAs(token).expectStatus().isEqualTo(429);

        // 150 s « passent » pour ce seau seulement : 150 jetons regagnés, soit une requête (100 jetons)
        travelInTime("request_rate_limiter.{sub:" + userId + "}.timestamp", 150);
        getAs(token).expectStatus().isOk();
        getAs(token).expectStatus().isEqualTo(429);
    }

    /** Recule l'horodatage de dernière recharge du seau (secondes, écrit par le script Lua de la gateway). */
    private static void travelInTime(String timestampKey, long seconds) throws Exception {
        String last = REDIS.execInContainer("redis-cli", "GET", timestampKey).getStdout().trim();
        long past = Long.parseLong(last) - seconds;
        REDIS.execInContainer("redis-cli", "SET", timestampKey, Long.toString(past), "KEEPTTL");
    }

    @Test
    void login_is_limited_per_client_ip() {
        String ip = "203.0.113." + (int) (Math.random() * 200);
        for (int i = 0; i < 2; i++) {
            login(ip).expectStatus().isOk();
        }
        login(ip).expectStatus().isEqualTo(429).expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");

        // Une autre adresse n'est pas bloquée
        login("198.51.100.7").expectStatus().isOk();
    }

    @Test
    void public_checkout_is_limited_per_client_ip() {
        String ip = "192.0.2." + (int) (Math.random() * 200);
        for (int i = 0; i < 2; i++) {
            checkout(ip).expectStatus().isOk();
        }
        checkout(ip).expectStatus().isEqualTo(429).expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
        checkout("198.51.100.9").expectStatus().isOk();
    }

    private WebTestClient.ResponseSpec checkout(String ip) {
        return client.post().uri("/api/acquirer/checkout/sessions").header("X-Real-IP", ip)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }

    private WebTestClient.ResponseSpec login(String ip) {
        return client.post().uri("/api/auth/login").header("X-Real-IP", ip)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }
}
