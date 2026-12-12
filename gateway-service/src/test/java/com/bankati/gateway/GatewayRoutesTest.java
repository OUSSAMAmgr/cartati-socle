package com.bankati.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Routes réelles de application.yml : chaque préfixe d'API mène au bon service (Eureka, lb://). */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cartati.rate-limit.enabled=false"})
class GatewayRoutesTest {

    static final TestJwts TOKENS = new TestJwts();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("cartati.security.jwt.public-key", TOKENS::publicKeyBase64);
    }

    @Autowired
    private RouteDefinitionLocator routes;

    @Test
    void every_api_prefix_is_routed_to_its_service() {
        List<RouteDefinition> definitions = routes.getRouteDefinitions().collectList().block();
        Map<String, URI> byPath = definitions.stream().collect(Collectors.toMap(
                d -> d.getPredicates().get(0).getArgs().values().iterator().next(), RouteDefinition::getUri));

        assertThat(byPath)
                .containsEntry("/api/auth/**", URI.create("lb://user-service"))
                .containsEntry("/api/users/**", URI.create("lb://user-service"))
                .containsEntry("/api/acquirer/**", URI.create("lb://acquirer-service"))
                .containsEntry("/api/switch/**", URI.create("lb://switch-service"))
                .containsEntry("/api/issuer/**", URI.create("lb://issuer-service"));
    }
}
