package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.AuditApi;
import de.makibytes.registerwerk.audit.api.AuditEventView;
import de.makibytes.registerwerk.audit.api.ChainVerificationView;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
class AuditApiImpl implements AuditApi {

    private final AuditEventRepository repository;
    private final AuditChainVerificationService chainVerificationService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final AuditEvidenceRenewalService renewalService;
    private final AuditEvidenceRenewals renewals;

    AuditApiImpl(AuditEventRepository repository, AuditChainVerificationService chainVerificationService,
                 org.springframework.jdbc.core.JdbcTemplate jdbc, AuditEvidenceRenewalService renewalService,
                 AuditEvidenceRenewals renewals) {
        this.jdbc = jdbc;
        this.renewalService = renewalService;
        this.renewals = renewals;
        this.repository = repository;
        this.chainVerificationService = chainVerificationService;
    }

    @Override
    public Page<AuditEventView> findBySubject(String subjectType, UUID subjectId, Pageable pageable) {
        return repository.findBySubjectTypeAndSubjectId(subjectType, subjectId, pageable).map(this::toView);
    }

    @Override
    public Page<AuditEventView> findByEventType(String eventType, Pageable pageable) {
        return repository.findByEventType(eventType, pageable).map(this::toView);
    }

    @Override
    public Page<AuditEventView> findByActor(UUID actorId, Pageable pageable) {
        return repository.findByActorId(actorId, pageable).map(this::toView);
    }

    @Override
    public Page<AuditEventView> findAll(Pageable pageable) {
        return repository.findAll(pageable).map(this::toView);
    }

    @Override
    public Page<AuditEventView> findFiltered(
            String subjectType, UUID subjectId, String eventType, UUID actorId,
            Instant from, Instant to, Pageable pageable) {
        return repository.findFiltered(subjectType, subjectId, eventType, actorId, from, to, pageable)
                .map(this::toView);
    }

    @Override
    public Optional<AuditEventView> findById(UUID id) {
        return repository.findById(id).map(this::toView);
    }

    @Override
    public Page<AuditEventView> findKycOverrideApprovals(String jurisdiction, Instant from, Instant to, Pageable pageable) {
        return repository.findKycOverrideApprovals(jurisdiction, from, to, pageable).map(this::toView);
    }

    @Override
    public List<AuditEventView> findForExport(
            String subjectType, UUID subjectId, String eventType, UUID actorId,
            Instant from, Instant to, Long afterSequenceNo, Pageable pageable) {
        return repository.findForExport(subjectType, subjectId, eventType, actorId, from, to,
                        afterSequenceNo != null ? afterSequenceNo : -1L, pageable)
                .stream().map(this::toView).toList();
    }

    @Override
    public ChainVerificationView chainVerificationStatus() {
        var r = chainVerificationService.lastResult();
        if (r == null) {
            return new ChainVerificationView(false, 0, null, null, "No audit chain verification has been recorded yet",
                    "UNKNOWN", null);
        }
        return toView(r);
    }

    @Override
    public void acknowledgeChainVerification(UUID verificationId, UUID actorId, String role, String note) {
        chainVerificationService.acknowledge(verificationId, actorId, role, note);
    }

    @Override
    public ChainVerificationView verifyChainNow() {
        return toView(chainVerificationService.verifyNow());
    }

    @Override
    public java.util.List<de.makibytes.registerwerk.audit.api.EvidenceRenewalView> evidenceRenewals() {
        return renewalService.list();
    }

    /** No surrounding transaction: the chain scan, the TSA call and the one INSERT each stand alone. */
    @Override
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public de.makibytes.registerwerk.audit.api.EvidenceRenewalView renewEvidenceNow() {
        long renewalNo = renewalService.renew(AuditEvidenceRenewalService.Reason.MANUAL).renewalNo();
        return renewals.coverage().renewals().stream().filter(s -> s.renewal().renewalNo() == renewalNo)
                .findFirst().map(AuditEvidenceRenewalService::view)
                .orElseThrow(() -> new IllegalStateException("Renewal " + renewalNo + " was stored but does not verify"));
    }

    @Override
    public de.makibytes.registerwerk.audit.api.ChainTipView chainTip() {
        var m = jdbc.queryForMap("SELECT entry_hash, sequence_no, updated_at FROM audit_chain_tip WHERE id = TRUE");
        Number seq = (Number) m.get("sequence_no");
        java.sql.Timestamp ts = (java.sql.Timestamp) m.get("updated_at");
        return new de.makibytes.registerwerk.audit.api.ChainTipView(seq != null ? seq.longValue() : null,
                hex((byte[]) m.get("entry_hash")), ts != null ? ts.toInstant() : null);
    }

    private ChainVerificationView toView(AuditChainVerificationService.VerificationResult r) {
        String status = chainVerificationService.status();
        boolean effectiveValid = r.valid() && !"BROKEN".equals(status);
        return new ChainVerificationView(effectiveValid, r.rowsChecked(), r.firstBrokenSeq(), r.checkedAt(), r.reason(),
                status, chainVerificationService.latestVerificationId());
    }

    private AuditEventView toView(AuditEvent e) {
        return new AuditEventView(e.getId(), e.getEventType(), e.getSubjectType(), e.getSubjectId(),
                e.getActorId(), e.getActorRole(), e.getPayload(), e.getOccurredAt(),
                e.getSequenceNo(), hex(e.getEntryHash()), hex(e.getEntrySig()),
                e.getReversesEventId(), e.getCorrelationId(), e.getCanonVersion(), hex(e.getPrevHash()), e.getRecordedAt());
    }

    private static String hex(byte[] bytes) {
        return bytes == null ? null : java.util.HexFormat.of().formatHex(bytes);
    }
}
