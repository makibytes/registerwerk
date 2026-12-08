package de.makibytes.registerwerk.audit;

import de.makibytes.registerwerk.audit.api.AuditEventView;
import de.makibytes.registerwerk.audit.api.ChainVerificationView;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Public API for querying the audit log. */
public interface AuditApi {

    Page<AuditEventView> findBySubject(String subjectType, UUID subjectId, Pageable pageable);

    Page<AuditEventView> findByEventType(String eventType, Pageable pageable);

    Page<AuditEventView> findByActor(UUID actorId, Pageable pageable);

    Page<AuditEventView> findAll(Pageable pageable);

    Page<AuditEventView> findFiltered(
            String subjectType, UUID subjectId, String eventType, UUID actorId,
            Instant from, Instant to, Pageable pageable);

    Optional<AuditEventView> findById(UUID id);

    Page<AuditEventView> findKycOverrideApprovals(String jurisdiction, Instant from, Instant to, Pageable pageable);

    /**
     * Backs the CSV/evidence export. {@code pageable} caps the row count (the controller
     * enforces a hard maximum) — this is a bounded extract for a date range or case, not an
     * unbounded dump of a partitioned, potentially very large table.
     */
    List<AuditEventView> findForExport(
            String subjectType, UUID subjectId, String eventType, UUID actorId,
            Instant from, Instant to, Long afterSequenceNo, Pageable pageable);

    /** Current chain tip (sequence + hash) for export completeness proofs. */
    de.makibytes.registerwerk.audit.api.ChainTipView chainTip();

    /** Most recently computed hash-chain verification result, without triggering a new scan. */
    ChainVerificationView chainVerificationStatus();

    /** Runs a full hash-chain verification scan now and returns the result. */
    ChainVerificationView verifyChainNow();

    /** The evidence renewals of the audit trail with what each is worth now, newest first. */
    java.util.List<de.makibytes.registerwerk.audit.api.EvidenceRenewalView> evidenceRenewals();

    /**
     * Verifies the chain and renews its evidence now (refused, IllegalStateException, for a chain that does not
     * verify, an empty chain, or without an audit signing key provider).
     */
    de.makibytes.registerwerk.audit.api.EvidenceRenewalView renewEvidenceNow();

    /** Acknowledges a broken chain verification (caller enforces dual control). */
    void acknowledgeChainVerification(UUID verificationId, UUID actorId, String role, String note);
}
