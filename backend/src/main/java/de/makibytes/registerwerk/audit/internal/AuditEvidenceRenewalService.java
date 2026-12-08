package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.EvidenceRenewalView;
import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DigestService;
import de.makibytes.registerwerk.crypto.api.TimestampService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Renews the evidence of the audit trail, in the manner of an RFC 4998 evidence record: hashes every anchor, the
 * previous renewal and the chain tip into a tree, signs its root with the algorithms the policy produces now and, with
 * a timestamp authority, has it timestamped. Runs when the last renewal is older than the interval and as soon as the
 * policy signs or hashes with other algorithms than the last renewal did, so a deprecated algorithm never leaves old
 * evidence without a current signature. Only a chain that verifies is renewed.
 */
@Component
class AuditEvidenceRenewalService {

    private static final Logger log = LoggerFactory.getLogger(AuditEvidenceRenewalService.class);

    enum Reason { SCHEDULED, POLICY, MANUAL }

    private final JdbcTemplate jdbc;
    private final AuditEvidenceRenewals renewals;
    private final AuditSignatures signatures;
    private final DigestService digests;
    private final CryptoPolicy policy;
    private final TimestampService timestamps;
    private final AuditChainVerificationService verifier;
    private final Optional<SigningKeyProvider> signingKeyProvider;
    private final boolean enabled;
    private final Duration interval;
    private final Counter failures;
    private volatile long ageCachedAt;
    private volatile double ageCached = -1;

    AuditEvidenceRenewalService(JdbcTemplate jdbc, AuditEvidenceRenewals renewals, AuditSignatures signatures,
                                DigestService digests, CryptoPolicy policy, TimestampService timestamps,
                                AuditChainVerificationService verifier, Optional<SigningKeyProvider> signingKeyProvider,
                                MeterRegistry meters,
                                @Value("${registerwerk.audit.evidence-renewal.enabled:true}") boolean enabled,
                                @Value("${registerwerk.audit.evidence-renewal.interval:P30D}") Duration interval) {
        this.jdbc = jdbc;
        this.renewals = renewals;
        this.signatures = signatures;
        this.digests = digests;
        this.policy = policy;
        this.timestamps = timestamps;
        this.verifier = verifier;
        this.signingKeyProvider = signingKeyProvider;
        this.enabled = enabled;
        this.interval = interval;
        this.failures = Counter.builder("registerwerk_audit_evidence_renewal_failures_total")
                .description("Evidence renewals of the audit trail that failed (chain did not verify, signing or TSA error)")
                .register(meters);
        Gauge.builder("registerwerk_audit_evidence_renewal_age_seconds", this, AuditEvidenceRenewalService::ageSeconds)
                .description("Seconds since the last evidence renewal of the audit trail; -1 when there is none")
                .register(meters);
    }

    @SchedulerLock(name = "auditEvidenceRenewal", lockAtMostFor = "PT30M")
    @Scheduled(cron = "${registerwerk.audit.evidence-renewal.cron:0 25 0 * * *}")
    void daily() {
        if (!enabled || signingKeyProvider.isEmpty()) {
            return;
        }
        try {
            renewIfDue();
        } catch (RuntimeException e) {
            log.error("Renewing the audit evidence failed; it is tried again tomorrow", e);
        }
    }

    /** Renews when due (see {@link #due}); returns the new renewal, or empty when none was due. */
    Optional<AuditEvidenceRenewals.Stored> renewIfDue() {
        Reason reason = due(renewals.latest(), Instant.now(), interval, policy.purpose(CryptoPurpose.AUDIT_ANCHOR).produce(),
                digests.algorithm(CryptoPurpose.AUDIT_HASH));
        return reason == null ? Optional.empty() : Optional.of(renew(reason));
    }

    /**
     * Due when there is no renewal yet, when the policy now signs anchors with another suite or hashes with another
     * algorithm than the last renewal, or when the last renewal is older than {@code interval}; otherwise null.
     */
    static Reason due(Optional<AuditEvidenceRenewals.Stored> latest, Instant now, Duration interval,
                      List<AlgorithmId> anchorSuite, AlgorithmId hash) {
        if (latest.isEmpty()) {
            return Reason.SCHEDULED;
        }
        AuditEvidenceRenewals.Stored last = latest.get();
        List<AlgorithmId> lastSuite;
        try {
            lastSuite = CompositeSignature.decode(last.sig()).algorithms();
        } catch (RuntimeException e) {
            lastSuite = List.of();
        }
        if (!lastSuite.equals(anchorSuite) || !hash.id().equals(last.digestAlg())) {
            return Reason.POLICY;
        }
        return last.renewedAt().plus(interval).isAfter(now) ? null : Reason.SCHEDULED;
    }

    /**
     * Verifies the chain, then renews. Refused (IllegalStateException) without a signing key provider, for an empty
     * chain, and for a chain that does not verify: a renewal must never vouch for something that does not hold.
     */
    AuditEvidenceRenewals.Stored renew(Reason reason) {
        try {
            return renewVerified(reason);
        } catch (RuntimeException e) {
            failures.increment();
            throw e;
        }
    }

    private AuditEvidenceRenewals.Stored renewVerified(Reason reason) {
        if (signingKeyProvider.isEmpty()) {
            throw new IllegalStateException("Audit evidence is renewed only with an audit signing key provider "
                    + "(registerwerk.audit.signing.provider)");
        }
        AuditChainVerificationService.VerificationResult verified = verifier.verifyNow();
        if (!verified.valid()) {
            throw new IllegalStateException("The audit chain does not verify (" + verified.reason()
                    + "); evidence is renewed only for a chain that verifies");
        }
        Map<String, Object> tip = jdbc.queryForMap("SELECT entry_hash, sequence_no FROM audit_chain_tip WHERE id = TRUE");
        byte[] tipHash = (byte[]) tip.get("entry_hash");
        Long tipSeq = tip.get("sequence_no") != null ? ((Number) tip.get("sequence_no")).longValue() : null;
        List<EvidenceRenewalTree.AnchorLeaf> anchors = renewals.anchors();
        if (tipHash == null && anchors.isEmpty()) {
            throw new IllegalStateException("The audit chain is empty; there is no evidence to renew");
        }
        Optional<AuditEvidenceRenewals.Stored> previous = renewals.latest();

        AlgorithmId hash = digests.algorithm(CryptoPurpose.AUDIT_HASH);
        List<byte[]> leaves = new ArrayList<>();
        previous.ifPresent(p -> leaves.add(p.asLeaf(AlgorithmId.parse(p.digestAlg()))));
        anchors.forEach(a -> leaves.add(EvidenceRenewalTree.anchorLeaf(a)));
        if (tipHash != null) {
            leaves.add(EvidenceRenewalTree.tipLeaf(tipSeq, tipHash));
        }
        byte[] root = EvidenceRenewalTree.root(data -> digests.hashWith(hash, data), leaves);
        long renewalNo = previous.map(p -> p.renewalNo() + 1).orElse(1L);
        Instant renewedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        byte[] statement = EvidenceRenewalTree.statement(renewalNo, renewedAt, hash, leaves.size(), root);
        byte[] sig = signatures.sign(CryptoPurpose.AUDIT_ANCHOR, statement);
        byte[] token = timestamps.isConfigured()
                ? timestamps.timestamp(EvidenceRenewalTree.timestamped(statement, sig)) : null;
        UUID[] anchorIds = anchors.stream().map(EvidenceRenewalTree.AnchorLeaf::id).toArray(UUID[]::new);

        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO audit_evidence_renewal (renewal_no, renewed_at, reason, digest_alg, "
                    + "anchor_ids, tip_sequence_no, tip_entry_hash, merkle_root, sig, timestamp_token) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            ps.setLong(1, renewalNo);
            ps.setTimestamp(2, Timestamp.from(renewedAt));
            ps.setString(3, reason.name());
            ps.setString(4, hash.id());
            ps.setArray(5, con.createArrayOf("uuid", anchorIds));
            ps.setObject(6, tipSeq);
            ps.setBytes(7, tipHash);
            ps.setBytes(8, root);
            ps.setBytes(9, sig);
            ps.setBytes(10, token);
            return ps;
        });
        ageCachedAt = 0;
        log.info("Audit evidence renewed: renewal {} ({}) over {} anchors and the chain up to sequence_no {}, {} root {}{}",
                renewalNo, reason, anchorIds.length, tipSeq, hash, HexFormat.of().formatHex(root),
                token != null ? ", timestamped by " + timestamps.authority() : ", not timestamped (no TSA configured)");
        return new AuditEvidenceRenewals.Stored(renewalNo, renewedAt, reason.name(), hash.id(), List.of(anchorIds), tipSeq,
                tipHash, root, sig, token);
    }

    /** Every renewal with what it is worth now, newest first. */
    List<EvidenceRenewalView> list() {
        AuditEvidenceRenewals.Coverage coverage = renewals.coverage();
        if (coverage.problem() != null) {
            throw new IllegalStateException("The evidence renewals do not verify: " + coverage.problem());
        }
        return coverage.renewals().reversed().stream().map(AuditEvidenceRenewalService::view).toList();
    }

    static EvidenceRenewalView view(AuditEvidenceRenewals.Status status) {
        AuditEvidenceRenewals.Stored r = status.renewal();
        Base64.Encoder b64 = Base64.getEncoder();
        byte[] statement = r.statement(AlgorithmId.parse(r.digestAlg()));
        var ts = status.timestamp();
        return new EvidenceRenewalView(r.renewalNo(), r.renewedAt(), r.reason(), r.digestAlg(), r.anchorIds().size(),
                r.tipSequenceNo(), HexFormat.of().formatHex(r.merkleRoot()), b64.encodeToString(statement),
                b64.encodeToString(r.sig()), status.signature().standing().name(), status.signature().problem(),
                r.timestampToken() != null ? b64.encodeToString(r.timestampToken()) : null,
                r.timestampToken() != null ? b64.encodeToString(EvidenceRenewalTree.timestamped(statement, r.sig())) : null,
                ts != null ? ts.time() : null, ts != null ? ts.authority() : null, ts != null ? ts.problem() : null,
                status.carrying(), status.carried());
    }

    private double ageSeconds() {
        long now = System.currentTimeMillis();
        if (now - ageCachedAt > 60_000) {
            try {
                Double age = jdbc.queryForObject(
                        "SELECT EXTRACT(EPOCH FROM (now() - max(renewed_at)))::float8 FROM audit_evidence_renewal", Double.class);
                ageCached = age != null ? age : -1;
            } catch (RuntimeException e) {
                ageCached = -1;
            }
            ageCachedAt = now;
        }
        return ageCached;
    }
}
