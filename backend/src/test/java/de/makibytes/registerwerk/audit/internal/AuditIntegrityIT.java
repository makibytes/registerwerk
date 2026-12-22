package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.AuditApi;
import de.makibytes.registerwerk.audit.events.AuditDeadLetteredEvent;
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
import org.springframework.transaction.event.TransactionalEventListener;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/** Phase 6 / K4: older rows verify before v3 rows; downgrade, tamper, truncation and anchor detection. */
@ApplicationModuleTest(extraIncludes = "crypto")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Audit integrity (canon v1-v3, downgrade, tail/head truncation, anchors, dead letter)")
class AuditIntegrityIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.default-admin.email", () -> "admin@test.local");
        registry.add("registerwerk.auth.default-admin.password", () -> "Sup3rSecret!");
    }

    @Autowired AuditChainVerificationService verifier;
    @Autowired AuditCanonicalJson canonical;
    @Autowired AuditAnchorService anchors;
    @Autowired AuditResubmissionJob resubmission;
    @Autowired AuditApi auditApi;
    @Autowired DeadLetterProbe deadLetters;
    @Autowired JdbcTemplate jdbc;

    private void publishAndWait(Scenario scenario, UUID subject) {
        scenario.publish(new KycApprovedEvent(subject, UUID.randomUUID(), "REGISTRY_ADMIN", Map.of()))
                .andWaitForStateChange(() -> jdbc.queryForObject(
                        "SELECT count(*) FROM audit_event WHERE subject_id = ?", Integer.class, subject))
                .andVerify(c -> assertThat(c).isGreaterThan(0));
    }

    private void noTrigger(Runnable r) {
        jdbc.execute("ALTER TABLE audit_event DISABLE TRIGGER trg_audit_event_immutable");
        try { r.run(); } finally {
            jdbc.execute("ALTER TABLE audit_event ENABLE TRIGGER trg_audit_event_immutable");
        }
    }

    /** Appends a row of an older canonical version exactly as its writer did, onto the current tip. */
    private void appendLegacy(String eventType, int version) {
        byte[] prev = jdbc.queryForObject("SELECT entry_hash FROM audit_chain_tip", byte[].class);
        long seq = jdbc.queryForObject("SELECT nextval('audit_event_seq')", Long.class);
        AuditEvent row = new AuditEvent();
        row.setEventType(eventType);
        row.setSubjectType("TEST");
        row.setSubjectId(UUID.randomUUID());
        row.setPayload(Map.of("a", "b"));
        row.setOccurredAt(java.time.Instant.parse("2026-01-02T03:04:05.123456Z"));
        row.setCanonVersion((short) version);
        row.setSequenceNo(seq);
        byte[] hash = AuditChainVerificationService.chainHash(version, prev, canonical.canonicalize(row), seq);
        assertThat(hash).hasSize(32);
        jdbc.update("""
                INSERT INTO audit_event (event_type, subject_type, subject_id, payload, occurred_at, sequence_no,
                                         prev_hash, entry_hash, canon_version)
                VALUES (?, 'TEST', ?, '{"a":"b"}'::jsonb, ?, ?, ?, ?, ?)
                """, eventType, row.getSubjectId(), java.sql.Timestamp.from(row.getOccurredAt()), seq, prev, hash,
                version);
        jdbc.update("UPDATE audit_chain_tip SET entry_hash = ?, sequence_no = ?, updated_at = now()", hash, seq);
    }

    @Test @Order(1)
    @DisplayName("v1 and v2 rows (SHA-256) verify before new v3 rows (SHA-384); v3 rows carry event time and recorded_at")
    void legacyRowsVerifyBeforeHybridRows(Scenario scenario) {
        // A database as an upgrade finds it: only rows written by earlier versions.
        noTrigger(() -> jdbc.update("DELETE FROM audit_event"));
        jdbc.update("UPDATE audit_chain_tip SET entry_hash = NULL, sequence_no = NULL, updated_at = now()");
        appendLegacy("LEGACY_V1", 1);
        appendLegacy("LEGACY_V2", 2);

        UUID subject = UUID.randomUUID();
        publishAndWait(scenario, subject);

        assertThat(jdbc.queryForObject("SELECT canon_version FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", Integer.class, subject)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT octet_length(entry_hash) FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", Integer.class, subject)).isEqualTo(48);
        assertThat(jdbc.queryForObject("SELECT recorded_at >= occurred_at FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", Boolean.class, subject)).isTrue();
        var result = verifier.verifyNow();
        assertThat(result.valid()).as(result.reason()).isTrue();
    }

    @Test @Order(2)
    @DisplayName("an older-version row after a v3 row is a downgrade, even with a consistent SHA-256 chain")
    void downgradeIsDetected(Scenario scenario) {
        publishAndWait(scenario, UUID.randomUUID());
        byte[] tip = jdbc.queryForObject("SELECT entry_hash FROM audit_chain_tip", byte[].class);
        Long tipSeq = jdbc.queryForObject("SELECT sequence_no FROM audit_chain_tip", Long.class);
        appendLegacy("FORGED_AS_OLD", 2);

        var broken = verifier.verifyNow();

        assertThat(broken.valid()).isFalse();
        assertThat(broken.reason()).contains("downgraded");
        noTrigger(() -> jdbc.update("DELETE FROM audit_event WHERE event_type = 'FORGED_AS_OLD'"));
        jdbc.update("UPDATE audit_chain_tip SET entry_hash = ?, sequence_no = ?, updated_at = now()", tip, tipSeq);
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test @Order(3)
    @DisplayName("tampering actor_id of a v2 row is detected (today's v1 hash did not cover it)")
    void tamperedActorDetected(Scenario scenario) {
        UUID subject = UUID.randomUUID();
        publishAndWait(scenario, subject);
        UUID original = jdbc.queryForObject("SELECT actor_id FROM audit_event WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", UUID.class, subject);
        noTrigger(() -> jdbc.update("UPDATE audit_event SET actor_id = ? WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", UUID.randomUUID(), subject));
        var broken = verifier.verifyNow();
        assertThat(broken.valid()).isFalse();
        noTrigger(() -> jdbc.update("UPDATE audit_event SET actor_id = ? WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", original, subject));
        noTrigger(() -> jdbc.update("UPDATE audit_event SET occurred_at = occurred_at + interval '1 second' WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", subject));
        assertThat(verifier.verifyNow().valid()).isFalse();
        noTrigger(() -> jdbc.update("UPDATE audit_event SET occurred_at = occurred_at - interval '1 second' WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", subject));
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test @Order(4)
    @DisplayName("deleting the newest rows and resetting the tip is caught by the signed daily anchor")
    void tailTruncationDetected(Scenario scenario) {
        publishAndWait(scenario, UUID.randomUUID());
        anchors.anchorNow();
        long anchorSeq = jdbc.queryForObject("SELECT sequence_no FROM audit_chain_anchor ORDER BY sequence_no DESC LIMIT 1", Long.class);
        jdbc.execute("DROP TABLE IF EXISTS audit_bak");
        jdbc.execute("CREATE TABLE audit_bak AS SELECT * FROM audit_event WHERE sequence_no = " + anchorSeq);
        byte[] tipHash = jdbc.queryForObject("SELECT entry_hash FROM audit_chain_tip", byte[].class);
        byte[] prev = jdbc.queryForObject("SELECT prev_hash FROM audit_event WHERE sequence_no = ?", byte[].class, anchorSeq);
        long prevSeq = jdbc.queryForObject("SELECT max(sequence_no) FROM audit_event WHERE sequence_no < ?", Long.class, anchorSeq);
        noTrigger(() -> jdbc.update("DELETE FROM audit_event WHERE sequence_no = ?", anchorSeq));
        jdbc.update("UPDATE audit_chain_tip SET entry_hash = ?, sequence_no = ?", prev, prevSeq);

        var r = verifier.verifyNow();
        assertThat(r.valid()).isFalse();
        assertThat(r.reason()).contains("anchor");

        noTrigger(() -> jdbc.execute("INSERT INTO audit_event SELECT * FROM audit_bak"));
        jdbc.update("UPDATE audit_chain_tip SET entry_hash = ?, sequence_no = ?", tipHash, anchorSeq);
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test @Order(5)
    @DisplayName("removing the first row (head truncation) is detected")
    void headTruncationDetected() {
        long first = jdbc.queryForObject("SELECT min(sequence_no) FROM audit_event", Long.class);
        jdbc.execute("DROP TABLE IF EXISTS audit_bak");
        jdbc.execute("CREATE TABLE audit_bak AS SELECT * FROM audit_event WHERE sequence_no = " + first);
        noTrigger(() -> jdbc.update("DELETE FROM audit_event WHERE sequence_no = ?", first));
        var r = verifier.verifyNow();
        assertThat(r.valid()).isFalse();
        noTrigger(() -> jdbc.execute("INSERT INTO audit_event SELECT * FROM audit_bak"));
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test @Order(6)
    @DisplayName("an unknown canon_version fails verification")
    void unknownVersionFails(Scenario scenario) {
        UUID subject = UUID.randomUUID();
        publishAndWait(scenario, subject);
        noTrigger(() -> jdbc.update("UPDATE audit_event SET canon_version = 9 WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", subject));
        assertThat(verifier.verifyNow().valid()).isFalse();
        // The version is part of the hashed envelope: relabelling a v4 row as v3 is a content-hash break, not a pass.
        noTrigger(() -> jdbc.update("UPDATE audit_event SET canon_version = 3 WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", subject));
        assertThat(verifier.verifyNow().valid()).isFalse();
        noTrigger(() -> jdbc.update("UPDATE audit_event SET canon_version = 4 WHERE subject_id = ? AND event_type = 'KYC_APPROVED'", subject));
        assertThat(verifier.verifyNow().valid()).isTrue();
    }

    @Test @Order(7)
    @DisplayName("TRUNCATE of audit_event is refused and the signing watermark is write-once")
    void truncateAndWatermarkGuards() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.execute("TRUNCATE audit_event"))
                .hasMessageContaining("truncated");
        jdbc.update("UPDATE audit_chain_meta SET signing_from_seq = 5 WHERE signing_from_seq IS NULL");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        jdbc.update("UPDATE audit_chain_meta SET signing_from_seq = 99"))
                .hasMessageContaining("write-once");
    }

    @Test @Order(8)
    @DisplayName("a publication that exhausted its attempts is dead-lettered, not retried forever")
    void poisonDeadLettered() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO event_publication (id, listener_id, event_type, serialized_event, publication_date, completion_attempts)
                VALUES (?, 'de.makibytes.registerwerk.audit.internal.AuditEventRecorder.on(de.makibytes.registerwerk.audit.internal.AuditRecord)',
                        'x.Poison', '{}', now() - interval '1 hour', 25)
                """, id);
        resubmission.runOnce();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event_dead_letter WHERE publication_id = ?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE id = ?", Integer.class, id)).isZero();
        // An after-commit listener (DORA opens an incident) must hear of it, so it has to be published in a transaction.
        assertThat(deadLetters.heard()).contains(id);
    }

    /** Stands in for the after-commit listeners of other modules, which this module test does not load. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Listeners {
        @Bean
        DeadLetterProbe deadLetterProbe() {
            return new DeadLetterProbe();
        }
    }

    static class DeadLetterProbe {
        private final List<UUID> heard = new CopyOnWriteArrayList<>();

        // Read through a method: the bean is a proxy, whose own fields are empty.
        List<UUID> heard() {
            return heard;
        }

        @TransactionalEventListener
        void on(AuditDeadLetteredEvent event) {
            heard.add(event.publicationId());
        }
    }

    @Test @Order(9)
    @DisplayName("export API exposes tip and v2 fields")
    void chainTipAndView(Scenario scenario) {
        publishAndWait(scenario, UUID.randomUUID());
        var tip = auditApi.chainTip();
        assertThat(tip.sequenceNo()).isNotNull();
        var rows = auditApi.findForExport(null, null, null, null, null, null, 0L, org.springframework.data.domain.PageRequest.of(0, 1000));
        assertThat(rows).isSortedAccordingTo(java.util.Comparator.comparing(v -> v.sequenceNo()));
        assertThat(rows.get(rows.size() - 1).entryHashHex()).isEqualTo(tip.entryHashHex());
    }
}
