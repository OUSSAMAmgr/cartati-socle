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
 * Seaux minuscules pour le test : 3 requêtes de rafale par utilisateur, 2 par IP sur /api/auth/**,
 * rechargés à 1 jeton par seconde.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "cartati.rate-limit.api.replenish-rate=1", "cartati.rate-limit.api.burst-capacity=3",
        "cartati.rate-limit.auth.replenish-rate=1", "cartati.rate-limit.auth.burst-capacity=2"})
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
    void bucket_refills_over_time() throws InterruptedException {
        String token = TOKENS.user(UUID.randomUUID(), "CLIENT");
        for (int i = 0; i < 4; i++) {
            getAs(token);
        }
        getAs(token).expectStatus().isEqualTo(429);

        Thread.sleep(1_500);
        getAs(token).expectStatus().isOk();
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

    private WebTestClient.ResponseSpec login(String ip) {
        return client.post().uri("/api/auth/login").header("X-Real-IP", ip)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }
}
