package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import de.makibytes.registerwerk.kyc.events.KycApprovedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.modulith.test.Scenario;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The audit chain through the crypto module: rows carry RWS2 signatures that name their keys, so replacing the signing
 * keys in the middle of the chain breaks nothing, and the evidence rules apply to a whole chain.
 */
@ApplicationModuleTest(extraIncludes = "crypto")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Audit chain - RWS2 signatures, key rotation in the middle, legacy format and compromise")
class AuditKeyRotationIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    static final Map<String, KeyPair> ROTATED = new ConcurrentHashMap<>();

    @TestConfiguration
    static class RotatedKeys {
        @Bean
        SigningKeySource rotatedKeySource() {
            return new SigningKeySource() {
                @Override
                public boolean supports(String provider) {
                    return "ROTATED".equals(provider);
                }

                @Override
                public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
                    KeyPair pair = ROTATED.get(keyRef);
                    return new SigningKey() {
                        @Override public String kid() { return kid; }
                        @Override public AlgorithmId algorithm() { return algorithm; }
                        @Override public byte[] sign(byte[] message) { return signWith(algorithm.jcaName(), pair, message); }
                    };
                }
            };
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.default-admin.email", () -> "admin@test.local");
        registry.add("registerwerk.auth.default-admin.password", () -> "Sup3rSecret!");
        registry.add("registerwerk.audit.signing.provider", () -> "ENV_VAR");
        registry.add("registerwerk.audit.signing.seed", () -> "rotation-test-seed");
    }

    @Autowired AuditChainVerificationService verifier;
    @Autowired AuditAnchorService anchors;
    @Autowired CryptoKeyAdmin keys;
    @Autowired JdbcTemplate jdbc;

    private static final UUID APPROVER = UUID.randomUUID();
    private static UUID firstSubject;
    private static UUID secondSubject;

    private static byte[] signWith(String jcaName, KeyPair pair, byte[] message) {
        try {
            Signature signature = Signature.getInstance(jcaName);
            signature.initSign(pair.getPrivate());
            signature.update(message);
            return signature.sign();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void publishAndWait(Scenario scenario, UUID subject) {
        scenario.publish(new KycApprovedEvent(subject, UUID.randomUUID(), "REGISTRY_ADMIN", Map.of()))
                .andWaitForStateChange(() -> jdbc.queryForObject(
                        "SELECT count(*) FROM audit_event WHERE subject_id = ?", Integer.class, subject))
                .andVerify(c -> assertThat(c).isGreaterThan(0));
    }

    /** The recorder appends asynchronously: wait until the lifecycle rows of a key change are in the chain. */
    private void awaitAuditRows(String eventType, int atLeast) {
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE event_type = ?", Integer.class, eventType) >= atLeast);
    }

    private CompositeSignature signatureOf(UUID subject) {
        return CompositeSignature.decode(jdbc.queryForObject(
                "SELECT entry_sig FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'",
                byte[].class, subject));
    }

    private void noTrigger(Runnable r) {
        jdbc.execute("ALTER TABLE audit_event DISABLE TRIGGER trg_audit_event_immutable");
        try { r.run(); } finally {
            jdbc.execute("ALTER TABLE audit_event ENABLE TRIGGER trg_audit_event_immutable");
        }
    }

    private CryptoKey registerOnly(CryptoPurpose purpose, AlgorithmId algorithm, String kid) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance(algorithm.jcaName()).generateKeyPair();
        ROTATED.put("rot/" + kid, pair);
        return keys.register(kid, purpose, algorithm, "ROTATED", "rot/" + kid, pair.getPublic().getEncoded(), null, "SYSTEM");
    }

    private CryptoKey registerAndActivate(CryptoPurpose purpose, AlgorithmId algorithm, String kid) throws Exception {
        registerOnly(purpose, algorithm, kid);
        return keys.activate(kid, null, "SYSTEM", APPROVER);
    }

    @Test
    @Order(1)
    @DisplayName("start-up registered the configured provider's keys and made them the active signing keys")
    void bootstrapRegistersProviderKeys() {
        List<CryptoKey> active = keys.list().stream().filter(k -> k.getState() == KeyState.ACTIVE).toList();

        for (CryptoPurpose purpose : AuditSigningKeyBootstrap.PURPOSES) {
            for (AlgorithmId algorithm : List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65)) {
                assertThat(active).as(purpose + "/" + algorithm).anyMatch(k -> k.getPurposeId().equals(purpose.id())
                        && k.getAlgorithmId().equals(algorithm.id()) && k.getProvider().equals("ENV"));
            }
        }
    }

    @Test
    @Order(2)
    @DisplayName("new rows are canon_version 4 and carry an RWS2 signature naming both algorithms and their keys")
    void rowsAreRws2(Scenario scenario) {
        firstSubject = UUID.randomUUID();
        publishAndWait(scenario, firstSubject);

        assertThat(jdbc.queryForObject("SELECT canon_version FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'",
                Integer.class, firstSubject)).isEqualTo(4);
        CompositeSignature signature = signatureOf(firstSubject);
        assertThat(signature.purpose()).isEqualTo(CryptoPurpose.AUDIT_ROW);
        assertThat(signature.algorithms()).containsExactly(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65);
        assertThat(signature.legs()).allSatisfy(leg -> assertThat(leg.kid()).startsWith("audit-row-"));
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test
    @Order(3)
    @DisplayName("replacing both signing keys in the middle of the chain: old and new rows both verify")
    void rotationInTheMiddle(Scenario scenario) throws Exception {
        List<String> before = signatureOf(firstSubject).legs().stream().map(CompositeSignature.Leg::kid).toList();

        registerAndActivate(CryptoPurpose.AUDIT_ROW, AlgorithmId.ED25519, "audit-row-ed25519-2027");
        registerAndActivate(CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "audit-row-mldsa65-2027");
        secondSubject = UUID.randomUUID();
        publishAndWait(scenario, secondSubject);

        assertThat(signatureOf(secondSubject).legs()).extracting(CompositeSignature.Leg::kid)
                .containsExactly("audit-row-ed25519-2027", "audit-row-mldsa65-2027");
        assertThat(signatureOf(firstSubject).legs()).extracting(CompositeSignature.Leg::kid).isEqualTo(before);
        assertThat(keys.list()).filteredOn(k -> before.contains(k.getKid()))
                .extracting(CryptoKey::getState).containsOnly(KeyState.VERIFY_ONLY);
        assertThat(verifier.verifyNow().valid()).as("a chain signed under two key generations").isTrue();
    }

    @Test
    @Order(4)
    @DisplayName("anchors are RWS2 too and verify next to the rotated rows")
    void anchorsAreRws2() {
        assertThat(anchors.anchorNow()).isTrue();

        byte[] anchorSig = jdbc.queryForObject("SELECT sig FROM audit_chain_anchor ORDER BY created_at DESC LIMIT 1", byte[].class);
        assertThat(CompositeSignature.looksLike(anchorSig)).isTrue();
        assertThat(CompositeSignature.decode(anchorSig).purpose()).isEqualTo(CryptoPurpose.AUDIT_ANCHOR);
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test
    @Order(5)
    @DisplayName("a canon_version 4 row cannot be passed off with a legacy-format signature")
    void legacyFormatOnV4RowIsABreak() {
        byte[] original = jdbc.queryForObject("SELECT entry_sig FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'",
                byte[].class, secondSubject);
        byte[] legacyShaped = HybridSignature.encode(new byte[64], new byte[3309]);

        noTrigger(() -> jdbc.update("UPDATE audit_event SET entry_sig = ? WHERE subject_id = ? AND event_type = 'KYC_APPROVED'",
                legacyShaped, secondSubject));
        var broken = verifier.verifyNow();
        assertThat(broken.valid()).isFalse();
        assertThat(broken.reason()).contains("legacy format");

        noTrigger(() -> jdbc.update("UPDATE audit_event SET entry_sig = ? WHERE subject_id = ? AND event_type = 'KYC_APPROVED'",
                original, secondSubject));
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test
    @Order(6)
    @DisplayName("a compromised classical key is replaced in one step; its rows degrade, the chain stays valid through ML-DSA")
    void compromisedClassicalKeyDegrades() throws Exception {
        registerOnly(CryptoPurpose.AUDIT_ROW, AlgorithmId.ED25519, "audit-row-ed25519-2028");

        keys.markCompromised("audit-row-ed25519-2027", "advisory", "audit-row-ed25519-2028", null, "SYSTEM", APPROVER);
        awaitAuditRows("CRYPTO_KEY_COMPROMISED", 1);
        awaitAuditRows("CRYPTO_KEY_ACTIVATED", 5);

        var result = verifier.verifyNow();
        assertThat(result.valid()).as(String.valueOf(result.reason())).isTrue();
    }

    @Test
    @Order(7)
    @DisplayName("once the quantum-resistant key is compromised too, the rows only those keys signed stop counting as evidence")
    void compromisedBothLegsBreaksTheRows() throws Exception {
        registerOnly(CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "audit-row-mldsa65-2028");

        keys.markCompromised("audit-row-mldsa65-2027", "advisory", "audit-row-mldsa65-2028", null, "SYSTEM", APPROVER);
        awaitAuditRows("CRYPTO_KEY_COMPROMISED", 2);
        awaitAuditRows("CRYPTO_KEY_ACTIVATED", 6);

        var result = verifier.verifyNow();
        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).contains("NOT_EVIDENCE");
    }

    @Test
    @Order(8)
    @DisplayName("the audit signing key cannot be compromised without a replacement: the record needs a key to be signed with")
    void auditKeyNeedsReplacement() {
        assertThatThrownBy(() -> keys.markCompromised("audit-row-ed25519-2028", "advisory", null, null, "SYSTEM", APPROVER))
                .hasMessageContaining("replacementKid");
    }
}
