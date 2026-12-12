package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.TestJwt;
import de.makibytes.registerwerk.audit.internal.AuditEventRepository;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.crypto.api.AlgorithmBrokenException;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.wallet.api.EvmSigner;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.internal.WalletDefaultService;
import de.makibytes.registerwerk.wallet.internal.WalletService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The emergency switch end to end, on a backend started with secp256k1 declared BROKEN: it still starts, an EVM wallet
 * names its address but signs nothing, a break-glass window lets it sign again (audited), and closing the window
 * closes the door.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("The emergency switch: secp256k1 declared BROKEN")
class CryptoEmergencySwitchIT {

    private static final String SECRET = "integration-test-jwt-secret-long-enough-for-hs512-64-bytes-xxx!!";

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.dev-secret", () -> SECRET);
        registry.add("registerwerk.crypto.algorithm-states.ecdsa-secp256k1", () -> "BROKEN");
    }

    @Autowired TestRestTemplate rest;
    @Autowired ChainConfigRepository chains;
    @Autowired ChainCryptoCapabilities capabilities;
    @Autowired WalletService wallets;
    @Autowired WalletDefaultService walletDefaults;
    @Autowired WalletSigner walletSigner;
    @Autowired AlgorithmOverrides overrides;
    @Autowired AuditEventRepository auditEvents;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;

    private ResponseEntity<String> status(String bearer) {
        HttpHeaders headers = new HttpHeaders();
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        return rest.exchange("http://localhost:" + port + "/api/v1/crypto/status", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
    }

    private void awaitAudit(UUID subject, String eventType) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(deadline)) {
            if (auditEvents.findAll().stream()
                    .anyMatch(e -> eventType.equals(e.getEventType()) && subject.equals(e.getSubjectId()))) {
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("No " + eventType + " audit event for " + subject);
    }

    @Test
    void blockedUntilABreakGlassWindowOpensAndAgainWhenItCloses() throws InterruptedException {
        // The capability registry was filled for every chain at start-up.
        assertThat(chains.findAll()).isNotEmpty()
                .allSatisfy(chain -> assertThat(capabilities.forChain(chain.getId())).isNotEmpty());

        // Everybody signed in sees the alarm; only staff see which chains it stops.
        assertThat(status(null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        String investor = status(TestJwt.mint(SECRET, UUID.randomUUID(), false, null, UUID.randomUUID(), "INVESTOR"))
                .getBody();
        assertThat(investor).contains("\"level\":\"BROKEN\"").contains("ecdsa-secp256k1").contains("\"blockedChains\":[]");
        String admin = status(TestJwt.mint(SECRET, UUID.randomUUID(), false, null, null, "REGISTRY_ADMIN")).getBody();
        assertThat(admin).contains("\"chainIdentifier\"");

        UUID actor = UUID.randomUUID();
        ChainConfig chain = chains.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.EVM).getFirst();
        OperatorWallet wallet = wallets.generate("emergency " + UUID.randomUUID(), OperatorWallet.WalletType.EVM,
                actor, "REGISTRY_ADMIN");
        walletDefaults.setDefault(chain.getId(), wallet.getId(), null, actor, "REGISTRY_ADMIN", null);
        EvmSigner signer = walletSigner.evmSignerForChain(chain.getId(), WalletRole.DEPLOYER);

        assertThat(signer.address()).isEqualToIgnoringCase(wallet.getAddress());
        assertThatThrownBy(() -> signer.signDigest(new byte[32])).isInstanceOf(AlgorithmBrokenException.class);

        AlgorithmOverride window = overrides.grant(AlgorithmId.ECDSA_SECP256K1, "freeze tokens", 10, actor,
                "REGISTRY_ADMIN", UUID.randomUUID());
        assertThat(signer.signDigest(new byte[32])).isNotNull();
        awaitAudit(window.getId(), "CRYPTO_ALGORITHM_OVERRIDE_GRANTED");
        assertThatThrownBy(() -> overrides.grant(AlgorithmId.ECDSA_SECP256K1, "again", 5, actor, "R", null))
                .isInstanceOf(InvalidStateTransitionException.class);
        // The database refuses a second open window even if two grants raced past the check.
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO crypto_algorithm_override (id, algorithm, reason, granted_by, expires_at)
                VALUES (gen_random_uuid(), 'ecdsa-secp256k1', 'race', gen_random_uuid(), now() + interval '1 hour')"""))
                .isInstanceOf(DataIntegrityViolationException.class);

        overrides.revoke(window.getId(), actor, "REGISTRY_ADMIN");
        assertThatThrownBy(() -> signer.signDigest(new byte[32])).isInstanceOf(AlgorithmBrokenException.class);
        awaitAudit(window.getId(), "CRYPTO_ALGORITHM_OVERRIDE_REVOKED");
        assertThat(overrides.open()).isEmpty();
        assertThat(overrides.history().getFirst().getId()).isEqualTo(window.getId());
    }
}
