package com.bankati.user.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * CFL-88 : un compte TEACHER créé avant la migration V3 devient RESILIENCE_TESTER, et l'ancien nom de rôle est
 * ensuite refusé par la base. Joué sur un vrai PostgreSQL (même image que l'environnement commun).
 */
@Testcontainers(disabledWithoutDocker = true)
class RoleRenameMigrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String INSERT = "INSERT INTO users (id, phone_number, first_name, last_name, national_id,"
            + " role, status, password_hash, must_change_password, created_at)"
            + " VALUES (gen_random_uuid(), '%s', 'Test', 'Role', '%s', '%s', 'ACTIVE', 'hash', false, now())";

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    @Test
    void existing_teacher_accounts_become_resilience_testers_and_the_old_name_is_refused() throws SQLException {
        flyway("2").migrate();
        try (Connection db = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); Statement sql = db.createStatement()) {
            sql.executeUpdate(INSERT.formatted("0655555551", "RT555551", "TEACHER"));

            flyway("latest").migrate();

            try (ResultSet rs = sql.executeQuery("SELECT role FROM users WHERE phone_number = '0655555551'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("role")).isEqualTo("RESILIENCE_TESTER");
            }
            assertThatThrownBy(() -> sql.executeUpdate(INSERT.formatted("0655555552", "RT555552", "TEACHER")))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("ck_users_role");
            assertThat(sql.executeUpdate(INSERT.formatted("0655555553", "RT555553", "RESILIENCE_TESTER")))
                    .isEqualTo(1);
        }
    }
}
