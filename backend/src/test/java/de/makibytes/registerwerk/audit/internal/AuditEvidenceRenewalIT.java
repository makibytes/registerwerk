package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.EvidenceRenewalView;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import de.makibytes.registerwerk.crypto.internal.TestTimestampAuthority;
import de.makibytes.registerwerk.kyc.events.KycApprovedEvent;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Evidence renewal end to end: renewals cover every anchor and the chain tip, are signed under the audit-anchor policy
 * and timestamped, chain to each other, detect rewritten anchors and renewals, and keep rows whose keys are marked
 * compromised afterwards counting as evidence.
 */
@ApplicationModuleTest(extraIncludes = "crypto")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Audit evidence renewal - tree over anchors and tip, signed and timestamped, carrying compromised-key rows")
class AuditEvidenceRenewalIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    static final TestTimestampAuthority TSA = TestTimestampAuthority.start();
    static final Map<String, KeyPair> REPLACEMENTS = new ConcurrentHashMap<>();

    @TestConfiguration
    static class ReplacementKeys {
        @Bean
        SigningKeySource replacementKeySource() {
            return new SigningKeySource() {
                @Override
                public boolean supports(String provider) {
                    return "REPLACEMENT".equals(provider);
                }

                @Override
                public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
                    KeyPair pair = REPLACEMENTS.get(keyRef);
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
        registry.add("registerwerk.audit.signing.seed", () -> "renewal-test-seed");
        registry.add("registerwerk.docsig.tsa-url", TSA::url);
    }

    @AfterAll
    static void stopTsa() {
        TSA.close();
    }

    @Autowired AuditEvidenceRenewalService renewalService;
    @Autowired AuditEvidenceRenewals renewals;
    @Autowired AuditChainVerificationService verifier;
    @Autowired AuditAnchorService anchors;
    @Autowired AuditSignatures signatures;
    @Autowired CryptoKeyAdmin keys;
    @Autowired JdbcTemplate jdbc;

    private static final UUID APPROVER = UUID.randomUUID();
    private static UUID subject;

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

    /** Every asynchronous audit write has landed in the chain. */
    private void awaitQuietChain() {
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM event_publication WHERE completion_date IS NULL", Integer.class) == 0);
    }

    private void withoutTrigger(String table, String trigger, Runnable change) {
        jdbc.execute("ALTER TABLE " + table + " DISABLE TRIGGER " + trigger);
        try {
            change.run();
        } finally {
            jdbc.execute("ALTER TABLE " + table + " ENABLE TRIGGER " + trigger);
        }
    }

    private String activeEnvKey(AlgorithmId algorithm) {
        return keys.list().stream().filter(k -> k.getPurposeId().equals(CryptoPurpose.AUDIT_ROW.id())
                        && k.getAlgorithmId().equals(algorithm.id()) && k.getState() == KeyState.ACTIVE)
                .map(CryptoKey::getKid).findFirst().orElseThrow();
    }

    /** Registers a PENDING replacement (its audit row is still signed by the current keys). */
    private String registerReplacement(AlgorithmId algorithm) throws Exception {
        String replacement = "audit-row-" + algorithm.id() + "-replacement";
        KeyPair pair = KeyPairGenerator.getInstance(algorithm.jcaName()).generateKeyPair();
        REPLACEMENTS.put("rep/" + replacement, pair);
        keys.register(replacement, CryptoPurpose.AUDIT_ROW, algorithm, "REPLACEMENT", "rep/" + replacement,
                pair.getPublic().getEncoded(), null, "SYSTEM");
        awaitQuietChain();
        return replacement;
    }

    /** Marks the active key compromised and activates the replacement: rows from here on are signed by it. */
    private void compromise(AlgorithmId algorithm, String replacement) {
        keys.markCompromised(activeEnvKey(algorithm), "advisory", replacement, null, "SYSTEM", APPROVER);
        awaitQuietChain();
    }

    @Test
    @Order(1)
    @DisplayName("a renewal covers every anchor and the chain tip, is signed under audit-anchor and timestamped")
    void firstRenewal(Scenario scenario) {
        subject = UUID.randomUUID();
        scenario.publish(new KycApprovedEvent(subject, UUID.randomUUID(), "REGISTRY_ADMIN", Map.of()))
                .andWaitForStateChange(() -> jdbc.queryForObject(
                        "SELECT count(*) FROM audit_event WHERE subject_id = ?", Integer.class, subject))
                .andVerify(c -> assertThat(c).isGreaterThan(0));
        awaitQuietChain();
        assertThat(anchors.anchorNow()).isTrue();

        AuditEvidenceRenewals.Stored renewal = renewalService.renew(AuditEvidenceRenewalService.Reason.MANUAL);

        assertThat(renewal.renewalNo()).isEqualTo(1);
        assertThat(renewal.anchorIds()).hasSize(jdbc.queryForObject("SELECT count(*) FROM audit_chain_anchor", Integer.class));
        assertThat(renewal.tipSequenceNo()).isEqualTo(
                jdbc.queryForObject("SELECT sequence_no FROM audit_chain_tip WHERE id = TRUE", Long.class));
        assertThat(renewal.digestAlg()).isEqualTo("sha384");
        assertThat(CompositeSignature.decode(renewal.sig()).purpose()).isEqualTo(CryptoPurpose.AUDIT_ANCHOR);
        assertThat(renewal.timestampToken()).isNotNull();
        assertThat(TSA.requests()).isPositive();

        assertThat(verifier.verifyNow().valid()).isTrue();
        AuditEvidenceRenewals.Coverage coverage = renewals.coverage();
        assertThat(coverage.carriedUpTo()).isEqualTo(renewal.tipSequenceNo());
        assertThat(coverage.carrying()).map(s -> s.renewal().renewalNo()).contains(1L);
        assertThat(renewalService.renewIfDue()).as("renewed a moment ago under the same policy").isEmpty();
    }

    @Test
    @Order(2)
    @DisplayName("the next renewal covers the previous one; the list shows which renewal carries")
    void secondRenewalCoversTheFirst() {
        AuditEvidenceRenewals.Stored second = renewalService.renew(AuditEvidenceRenewalService.Reason.MANUAL);
        assertThat(second.renewalNo()).isEqualTo(2);

        List<EvidenceRenewalView> list = renewalService.list();
        assertThat(list).extracting(EvidenceRenewalView::renewalNo).containsExactly(2L, 1L);
        assertThat(list.get(0).carrying()).isTrue();
        assertThat(list.get(1).carrying()).isFalse();
        assertThat(list).allSatisfy(view -> {
            assertThat(view.carried()).isTrue();
            assertThat(view.signatureStanding()).isEqualTo("EVIDENCE");
            assertThat(view.timestampTime()).isNotNull();
            assertThat(view.timestampProblem()).isNull();
            assertThat(view.timestampAuthority()).contains("Test TSA");
        });
    }

    @Test
    @Order(3)
    @DisplayName("a rewritten anchor or renewal timestamp breaks verification, and a chain that does not verify is not renewed")
    void tamperingIsABreak() {
        UUID anchorId = jdbc.queryForObject("SELECT id FROM audit_chain_anchor ORDER BY created_at LIMIT 1", UUID.class);
        byte[] sig = jdbc.queryForObject("SELECT sig FROM audit_chain_anchor WHERE id = ?", byte[].class, anchorId);
        byte[] altered = sig.clone();
        altered[altered.length - 1] ^= 0x01;
        withoutTrigger("audit_chain_anchor", "trg_audit_chain_anchor_immutable",
                () -> jdbc.update("UPDATE audit_chain_anchor SET sig = ? WHERE id = ?", altered, anchorId));
        try {
            var broken = verifier.verifyNow();
            assertThat(broken.valid()).isFalse();
            assertThat(broken.reason()).contains("evidence renewal: renewal 1: the hash tree does not match");
            assertThatThrownBy(() -> renewalService.renew(AuditEvidenceRenewalService.Reason.MANUAL))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("does not verify");
        } finally {
            withoutTrigger("audit_chain_anchor", "trg_audit_chain_anchor_immutable",
                    () -> jdbc.update("UPDATE audit_chain_anchor SET sig = ? WHERE id = ?", sig, anchorId));
        }

        byte[] token = jdbc.queryForObject("SELECT timestamp_token FROM audit_evidence_renewal WHERE renewal_no = 2", byte[].class);
        byte[] otherToken = jdbc.queryForObject("SELECT timestamp_token FROM audit_evidence_renewal WHERE renewal_no = 1", byte[].class);
        withoutTrigger("audit_evidence_renewal", "trg_audit_evidence_renewal_immutable",
                () -> jdbc.update("UPDATE audit_evidence_renewal SET timestamp_token = ? WHERE renewal_no = 2", otherToken));
        try {
            var broken = verifier.verifyNow();
            assertThat(broken.valid()).isFalse();
            assertThat(broken.reason()).contains("renewal 2: timestamp").contains("message imprint differs");
        } finally {
            withoutTrigger("audit_evidence_renewal", "trg_audit_evidence_renewal_immutable",
                    () -> jdbc.update("UPDATE audit_evidence_renewal SET timestamp_token = ? WHERE renewal_no = 2", token));
        }
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test
    @Order(4)
    @DisplayName("both row keys marked compromised after a renewal: the rows it covers stay evidence")
    void renewalCarriesRowsOfLaterCompromisedKeys() throws Exception {
        compromise(AlgorithmId.ED25519, registerReplacement(AlgorithmId.ED25519));
        String mlDsaReplacement = registerReplacement(AlgorithmId.ML_DSA_65);
        AuditEvidenceRenewals.Stored renewal = renewalService.renew(AuditEvidenceRenewalService.Reason.MANUAL);
        // Every row up to the renewal's tip was signed by keys that are compromised once this returns; every row after
        // it by the replacements.
        compromise(AlgorithmId.ML_DSA_65, mlDsaReplacement);

        Map<String, Object> row = jdbc.queryForMap("SELECT sequence_no, entry_hash, entry_sig FROM audit_event "
                + "WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", subject);
        AuditSignatures.Check own = signatures.check(CryptoPurpose.AUDIT_ROW, true, (byte[]) row.get("entry_hash"),
                (byte[]) row.get("entry_sig"));
        assertThat(own.standing()).as("both keys that signed the row are compromised now")
                .isEqualTo(AuditSignatures.Standing.NOT_EVIDENCE);
        assertThat(((Number) row.get("sequence_no")).longValue()).isLessThanOrEqualTo(renewal.tipSequenceNo());

        var result = verifier.verifyNow();
        assertThat(result.valid()).as(String.valueOf(result.reason())).isTrue();
        assertThat(renewals.coverage().carriedUpTo()).isEqualTo(renewal.tipSequenceNo());
    }
}
