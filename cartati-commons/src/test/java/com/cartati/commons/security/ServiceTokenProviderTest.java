package com.cartati.commons.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ServiceTokenProviderTest {

    private static final String TOKEN_URI = "http://user-service:8081/api/auth/token";
    private static final ServiceAuthProperties PROPERTIES = new ServiceAuthProperties("acquirer-service",
            "secret-de-test-acquereur-0123456789", TOKEN_URI, Duration.ofSeconds(30), Duration.ofSeconds(3));

    private MockRestServiceServer server;
    private RestClient restClient;
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T10:00:00Z"));

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        restClient = builder.build();
    }

    private ServiceTokenProvider provider() {
        return new ServiceTokenProvider(PROPERTIES, restClient, clock);
    }

    private static String tokenResponse(String token, int expiresIn) {
        return "{\"access_token\":\"" + token + "\",\"token_type\":\"Bearer\",\"expires_in\":" + expiresIn + "}";
    }

    @Test
    void token_is_requested_once_with_client_credentials_then_served_from_cache() {
        server.expect(once(), requestTo(TOKEN_URI))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", org.hamcrest.Matchers.startsWith("application/x-www-form-urlencoded")))
                .andExpect(content().formDataContains(java.util.Map.of("grant_type", "client_credentials",
                        "client_id", "acquirer-service", "client_secret", "secret-de-test-acquereur-0123456789")))
                .andRespond(withSuccess(tokenResponse("jwt-1", 300), MediaType.APPLICATION_JSON));

        ServiceTokenProvider provider = provider();
        assertThat(provider.token()).isEqualTo("jwt-1");
        clock.advance(Duration.ofSeconds(200));
        assertThat(provider.token()).isEqualTo("jwt-1");
        server.verify();
    }

    @Test
    void token_is_renewed_shortly_before_expiry() {
        server.expect(twice(), requestTo(TOKEN_URI))
                .andRespond(withSuccess(tokenResponse("jwt", 300), MediaType.APPLICATION_JSON));

        ServiceTokenProvider provider = provider();
        provider.token();
        clock.advance(Duration.ofSeconds(271)); // reste 29 s < 30 s de marge
        provider.token();
        server.verify();
    }

    @Test
    void refused_credentials_raise_a_service_authentication_exception() {
        server.expect(requestTo(TOKEN_URI)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> provider().token())
                .isInstanceOf(ServiceTokenProvider.ServiceAuthenticationException.class)
                .hasMessageContaining(TOKEN_URI)
                .hasMessageNotContaining("secret");
    }

    @Test
    void twenty_concurrent_callers_trigger_a_single_token_request() throws Exception {
        server.expect(once(), requestTo(TOKEN_URI))
                .andRespond(withSuccess(tokenResponse("jwt-unique", 300), MediaType.APPLICATION_JSON));
        ServiceTokenProvider provider = provider();
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return provider.token();
                }));
            }
            start.countDown();
            for (Future<String> result : results) {
                assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo("jwt-unique");
            }
            server.verify();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void interceptor_adds_the_bearer_token_and_forgets_it_after_a_401() {
        server.expect(twice(), requestTo(TOKEN_URI))
                .andRespond(withSuccess(tokenResponse("jwt-s", 300), MediaType.APPLICATION_JSON));
        ServiceTokenProvider provider = provider();

        RestClient.Builder callerBuilder = RestClient.builder()
                .requestInterceptor(new ServiceTokenInterceptor(provider));
        MockRestServiceServer issuer = MockRestServiceServer.bindTo(callerBuilder).build();
        RestClient caller = callerBuilder.build();
        issuer.expect(requestTo("http://issuer/api/issuer/authorizations"))
                .andExpect(header("Authorization", "Bearer jwt-s"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        issuer.expect(requestTo("http://issuer/api/issuer/authorizations"))
                .andExpect(header("Authorization", "Bearer jwt-s"))
                .andRespond(withSuccess());

        assertThatThrownBy(() -> caller.post().uri("http://issuer/api/issuer/authorizations").retrieve().toBodilessEntity())
                .isInstanceOf(org.springframework.web.client.HttpClientErrorException.Unauthorized.class);
        caller.post().uri("http://issuer/api/issuer/authorizations").retrieve().toBodilessEntity();

        issuer.verify();
        server.verify(); // 2 demandes de jeton : le 401 a invalidé le cache
    }

    @Test
    void auto_configuration_is_active_only_with_a_client_id() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CartatiServiceAuthAutoConfiguration.class));

        runner.run(context -> assertThat(context).doesNotHaveBean(ServiceTokenProvider.class));
        runner.withPropertyValues("cartati.service-auth.client-id=switch-service",
                        "cartati.service-auth.client-secret=secret-de-test-switch-0123456789abcd")
                .run(context -> assertThat(context)
                        .hasSingleBean(ServiceTokenProvider.class)
                        .hasSingleBean(ServiceTokenInterceptor.class));
    }

    /** Horloge réglable : simule le passage du temps sans attendre. */
    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
