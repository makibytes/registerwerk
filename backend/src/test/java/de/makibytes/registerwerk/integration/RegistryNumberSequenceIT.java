package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.TestPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V22 replaces the in-memory counter behind entity and asset numbers with a sequence. An installation that already
 * has numbers from the counter must continue after the highest one, whichever of the two tables holds it.
 */
@Testcontainers
@DisplayName("V22: entity and asset numbers continue after those already used")
class RegistryNumberSequenceIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestPostgres.IMAGE);

    private static Flyway flyway(DriverManagerDataSource ds, String target) {
        return Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(target).load();
    }

    @Test
    void startsAfterTheHighestNumberInEitherTable() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        flyway(ds, "21").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        UUID issuer = UUID.randomUUID();
        jdbc.update("INSERT INTO legal_entity (id, entity_number, type, current_name) VALUES (?, ?, 'ISSUER', 'A')",
                issuer, "ENT-2025-000041");
        jdbc.update("INSERT INTO legal_entity (id, entity_number, type, current_name) VALUES (?, ?, 'ISSUER', 'B')",
                UUID.randomUUID(), "DEMO-MC-001");
        jdbc.update("INSERT INTO asset (id, asset_number, issuer_id, name, token_standard) VALUES (?, ?, ?, 'N', 'ERC20')",
                UUID.randomUUID(), "ENT-2026-000057", issuer);

        flyway(ds, "22").migrate();

        assertThat(next(jdbc)).isEqualTo(58);
        assertThat(next(jdbc)).isEqualTo(59);
    }

    private static long next(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT nextval('registry_number_seq')", Long.class);
    }
}
