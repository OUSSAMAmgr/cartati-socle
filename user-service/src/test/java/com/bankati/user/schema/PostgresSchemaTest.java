package com.bankati.user.schema;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.bankati.user.domain.RefreshToken;
import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;
import com.bankati.user.repository.RefreshTokenRepository;
import com.bankati.user.repository.UserRepository;

/**
 * Les migrations Flyway jouées sur un vrai PostgreSQL (même image que l'environnement commun) puis validées
 * par Hibernate (ddl-auto=validate). Régression : CHAR(64) vu comme bpchar faisait échouer le démarrage, que
 * les tests H2 ne voyaient pas.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PostgresSchemaTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Test
    void migrations_match_the_entities_and_refresh_tokens_round_trip() {
        User user = userRepository.save(User.create("0677777777", "Pg", "Test", null, "PG777", Role.MERCHANT,
                "hash", null));
        String hash = "a".repeat(64);
        refreshTokenRepository.save(RefreshToken.create(user.getId(), hash, java.time.Instant.now(),
                java.time.Instant.now().plusSeconds(60)));

        assertThat(refreshTokenRepository.findByTokenHash(hash)).isPresent();
        assertThat(userRepository.findByPhoneNumber("0677777777")).get()
                .extracting(User::getRole).isEqualTo(Role.MERCHANT);
    }
}
