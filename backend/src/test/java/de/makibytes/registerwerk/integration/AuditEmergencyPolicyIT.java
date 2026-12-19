package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.RegisterwerkApplication;
import de.makibytes.registerwerk.audit.AuditApi;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The audit trail on the configuration the playbook leads to when elliptic curves are broken: Ed25519 declared BROKEN
 * and every audit artefact produced with ML-DSA-65 alone. The backend must start, record, sign and verify.
 */
@SpringBootTest(classes = RegisterwerkApplication.class)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Emergency drill: the audit trail with Ed25519 declared BROKEN")
class AuditEmergencyPolicyIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.dev-secret",
                () -> "integration-test-jwt-secret-long-enough-for-hs512-64-bytes-xxx!!");
        registry.add("registerwerk.audit.signing.provider", () -> "ENV_VAR");
        registry.add("registerwerk.audit.signing.seed", () -> "emergency-drill-seed");
        registry.add("registerwerk.crypto.algorithm-states.ed25519", () -> "BROKEN");
        for (String purpose : List.of("audit-row", "audit-anchor", "audit-export")) {
            registry.add("registerwerk.crypto.purposes." + purpose + ".produce", () -> "ml-dsa-65");
        }
    }

    @Autowired AlgorithmOverrides overrides;
    @Autowired AuditApi audit;
    @Autowired JdbcTemplate jdbc;

    @Test
    void recordsSignsAndVerifies() throws InterruptedException {
        // Any audited action will do; this one is what an operator does in exactly this situation.
        overrides.grant(AlgorithmId.ED25519, "drill", 5, UUID.randomUUID(), "REGISTRY_ADMIN", UUID.randomUUID());

        byte[] signature = awaitSignature("CRYPTO_ALGORITHM_OVERRIDE_GRANTED");

        assertThat(CompositeSignature.decode(signature).algorithms()).containsExactly(AlgorithmId.ML_DSA_65);
        assertThat(audit.verifyChainNow().valid()).isTrue();
    }

    @Test
    void theKeysTheStartActivatesAreAuditedAtOnce() throws InterruptedException {
        // Two algorithms for each of three purposes. A record that failed for want of a key would only be retried after
        // two minutes, so all six have to be there within the time waited here.
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        int recorded = 0;
        while (recorded < 6 && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
            recorded = jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE event_type = 'CRYPTO_KEY_ACTIVATED'", Integer.class);
        }
        assertThat(recorded).isEqualTo(6);
    }

    private byte[] awaitSignature(String eventType) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (Instant.now().isBefore(deadline)) {
            List<byte[]> found = jdbc.queryForList(
                    "SELECT entry_sig FROM audit_event WHERE event_type = ?", byte[].class, eventType);
            if (!found.isEmpty()) {
                return found.getFirst();
            }
            Thread.sleep(200);
        }
        throw new AssertionError("No " + eventType + " audit event");
    }
}
