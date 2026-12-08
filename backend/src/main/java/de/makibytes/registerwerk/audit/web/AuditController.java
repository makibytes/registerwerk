package de.makibytes.registerwerk.audit.web;

import de.makibytes.registerwerk.crypto.api.Hashes;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import de.makibytes.registerwerk.audit.AuditApi;
import de.makibytes.registerwerk.audit.api.AuditEventView;
import de.makibytes.registerwerk.audit.api.ChainVerificationView;
import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.SignatureService;
import de.makibytes.registerwerk.shared.CsvWriter;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.api.PageResponse;

@RestController
@RequestMapping("/api/v1/audit")
@PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'AUDIT')")
@Validated
public class AuditController {

    /** Hard cap on a single export, independent of what the caller requests — audit_event is a
     *  partitioned, potentially very large table, and this is meant for a bounded date range or
     *  case, not an unbounded dump. */
    private static final int MAX_EXPORT_ROWS = 50_000;
    /** Signed rows carry a ~3.4 kB hybrid signature each; larger extracts continue via {@code afterSeq}. */
    private static final int MAX_SIGNED_EXPORT_ROWS = 10_000;

    private final AuditApi auditApi;
    private final tools.jackson.databind.ObjectMapper objectMapper;
    private final Optional<SigningKeyProvider> signingKeyProvider;
    private final SignatureService signatures;

    public AuditController(AuditApi auditApi, tools.jackson.databind.ObjectMapper objectMapper,
                            Optional<SigningKeyProvider> signingKeyProvider, SignatureService signatures) {
        this.auditApi = auditApi;
        this.objectMapper = objectMapper;
        this.signingKeyProvider = signingKeyProvider;
        this.signatures = signatures;
    }

    @GetMapping("/events")
    public ResponseEntity<PageResponse<AuditEventView>> searchEvents(
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) UUID subjectId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            Pageable pageable) {

        if (subjectType != null || subjectId != null || eventType != null || actorId != null
                || from != null || to != null) {
            return ResponseEntity.ok(PageResponse.of(
                    auditApi.findFiltered(subjectType, subjectId, eventType, actorId, from, to, pageable)));
        }
        return ResponseEntity.ok(PageResponse.of(auditApi.findAll(pageable)));
    }

    @GetMapping("/reports/kyc-overrides")
    public ResponseEntity<PageResponse<AuditEventView>> kycOverrideReport(
            @RequestParam(required = false) String jurisdiction,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            Pageable pageable) {
        return ResponseEntity.ok(PageResponse.of(auditApi.findKycOverrideApprovals(jurisdiction, from, to, pageable)));
    }

    /**
     * CSV/evidence export for a date range or case — previously the only exports anywhere in
     * the portal were per-customer PDFs, so compliance couldn't hand an auditor a data extract
     * without direct database access, and the audit hash-chain's tamper-evidence work never
     * surfaced anywhere that pays off. Not signed — see {@code /events/export/signed} for the
     * Ed25519-signed extract.
     */
    @GetMapping(value = "/events/export", produces = "text/csv")
    public ResponseEntity<String> exportEvents(
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) UUID subjectId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Long afterSeq,
            @RequestParam(defaultValue = "" + MAX_EXPORT_ROWS) @Min(1) @Max(MAX_EXPORT_ROWS) int limit) {
        List<AuditEventView> fetched = auditApi.findForExport(
                subjectType, subjectId, eventType, actorId, from, to, afterSeq, PageRequest.of(0, limit + 1));
        boolean truncated = fetched.size() > limit;
        List<AuditEventView> events = truncated ? fetched.subList(0, limit) : fetched;
        String csv = exportHeader(events, truncated) + toCsv(events);
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"audit-export.csv\"")
                .body(csv);
    }

    /**
     * Completeness block ({@code # key=value} lines) printed before the CSV header and covered by the
     * file signature: sequence range, row count, truncation + continuation cursor, and the chain tip
     * at export time. Rows carry {@code prevHash}/{@code entryHash}, so a verifier can check the links
     * between consecutive rows and compare the last row with {@code tipEntryHash}.
     */
    private String exportHeader(List<AuditEventView> events, boolean truncated) {
        Long first = events.isEmpty() ? null : events.get(0).sequenceNo();
        Long last = events.isEmpty() ? null : events.get(events.size() - 1).sequenceNo();
        var tip = auditApi.chainTip();
        StringBuilder sb = new StringBuilder();
        sb.append("# exportFormat=registerwerk-audit-export/4\r\n");
        sb.append("# firstSeq=").append(first == null ? "" : first).append("\r\n");
        sb.append("# lastSeq=").append(last == null ? "" : last).append("\r\n");
        sb.append("# rowCount=").append(events.size()).append("\r\n");
        sb.append("# truncated=").append(truncated).append("\r\n");
        sb.append("# nextAfterSeq=").append(truncated && last != null ? last : "").append("\r\n");
        sb.append("# tipSeq=").append(tip == null || tip.sequenceNo() == null ? "" : tip.sequenceNo()).append("\r\n");
        sb.append("# tipEntryHash=").append(tip == null || tip.entryHashHex() == null ? "" : tip.entryHashHex()).append("\r\n");
        sb.append("# exportedAt=").append(Instant.now()).append("\r\n");
        return sb.toString();
    }

    private String toCsv(List<AuditEventView> events) {
        List<String> header = List.of(
                "id", "eventType", "subjectType", "subjectId", "actorId", "actorRole", "occurredAt", "payload",
                "sequenceNo", "correlationId", "reversesEventId");
        List<List<Object>> rows = events.stream().map(e -> List.<Object>of(
                e.id(), e.eventType(), nullToEmpty(e.subjectType()), nullToEmpty(e.subjectId()),
                nullToEmpty(e.actorId()), nullToEmpty(e.actorRole()), e.occurredAt(),
                serializePayload(e.payload()), nullToEmpty(e.sequenceNo()),
                nullToEmpty(e.correlationId()), nullToEmpty(e.reversesEventId())
        )).toList();
        return CsvWriter.write(header, rows);
    }

    /**
     * Signed evidence export: the same bounded extract as {@link #exportEvents} plus each row's hash-chain
     * position ({@code sequenceNo}, {@code entryHash}) and signature ({@code entrySig}). The file is signed
     * as a whole, so a recipient can prove it is exactly what was exported without trusting the transport
     * or storage in between. The signature is an {@code RWS2} composite under the {@code audit-export} purpose
     * (by default Ed25519 and ML-DSA-65, both must verify; the crypto policy decides) over the SHA-384 digest of
     * everything before the trailer:
     *
     * <pre>
     * # digest-sha384=&lt;hex&gt;
     * # signature-rws2=&lt;base64&gt;
     * </pre>
     *
     * The container names the algorithm and the key id of every leg, so the keys can be replaced without
     * invalidating exports already handed out. It is too large for a response header, so it lives only in the
     * trailer; the digest and the key ids are repeated in headers. Verify with
     * {@code scripts/verify-audit-export.mjs} against the public key list at {@code /api/v1/public/crypto/keys}.
     * Without a signing provider the export is unsigned ({@code X-Export-Signed: false}, no trailer).
     */
    @GetMapping(value = "/events/export/signed", produces = "text/csv")
    public ResponseEntity<String> exportEventsSigned(
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) UUID subjectId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Long afterSeq,
            @RequestParam(defaultValue = "" + MAX_SIGNED_EXPORT_ROWS)
                    @Min(1) @Max(MAX_SIGNED_EXPORT_ROWS) int limit) {
        List<AuditEventView> fetched = auditApi.findForExport(
                subjectType, subjectId, eventType, actorId, from, to, afterSeq, PageRequest.of(0, limit + 1));
        boolean truncated = fetched.size() > limit;
        List<AuditEventView> events = truncated ? fetched.subList(0, limit) : fetched;
        String csv = exportHeader(events, truncated) + toSignedCsv(events);
        byte[] digest = sha384(csv.getBytes(StandardCharsets.UTF_8));
        String digestHex = HexFormat.of().formatHex(digest);

        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"audit-export-signed.csv\"")
                .header("X-Export-Truncated", Boolean.toString(truncated))
                .header("X-Export-Digest-SHA-384", digestHex);

        return signingKeyProvider
                .map(provider -> {
                    byte[] container = signatures.sign(CryptoPurpose.AUDIT_EXPORT, digest);
                    String trailer = "# digest-sha384=" + digestHex + "\r\n"
                            + "# signature-rws2=" + Base64.getEncoder().encodeToString(container) + "\r\n";
                    String keys = CompositeSignature.decode(container).legs().stream()
                            .map(leg -> leg.algorithm().id() + ":" + leg.kid())
                            .collect(java.util.stream.Collectors.joining(","));
                    return response
                            .header("X-Export-Signed", "true")
                            .header("X-Export-Signature-Keys", keys)
                            .header("X-Audit-Signing-Key-Name", provider.name())
                            .body(csv + trailer);
                })
                .orElseGet(() -> response
                        .header("X-Export-Signed", "false")
                        .body(csv));
    }

    /**
     * The public keys an auditor needs to verify {@code /events/export/signed} and rows' {@code entrySig}
     * (X.509 SubjectPublicKeyInfo, base64). {@code configured: false} (200) rather than 404 when no signing
     * provider is active, so "not configured here" differs from a wrong URL.
     */
    @GetMapping("/signing-key")
    public ResponseEntity<SigningKeyResponse> signingKey() {
        Base64.Encoder base64 = Base64.getEncoder();
        return ResponseEntity.ok(signingKeyProvider
                .map(p -> new SigningKeyResponse(true, p.name(), base64.encodeToString(p.publicKeys().ed25519()),
                        base64.encodeToString(p.publicKeys().mlDsa65()), p.createdAt()))
                .orElseGet(() -> new SigningKeyResponse(false, null, null, null, null)));
    }

    public record SigningKeyResponse(boolean configured, String name, String ed25519PublicKeyBase64,
                                     String mlDsa65PublicKeyBase64, Instant createdAt) {}

    private String toSignedCsv(List<AuditEventView> events) {
        List<String> header = List.of(
                "id", "eventType", "subjectType", "subjectId", "actorId", "actorRole", "occurredAt", "payload",
                "sequenceNo", "entryHash", "entrySig", "canonVersion", "prevHash", "correlationId", "reversesEventId",
                "recordedAt");
        List<List<Object>> rows = events.stream().map(e -> List.<Object>of(
                e.id(), e.eventType(), nullToEmpty(e.subjectType()), nullToEmpty(e.subjectId()),
                nullToEmpty(e.actorId()), nullToEmpty(e.actorRole()), e.occurredAt(),
                serializePayload(e.payload()), nullToEmpty(e.sequenceNo()),
                nullToEmpty(e.entryHashHex()), nullToEmpty(e.entrySigHex()), e.canonVersion(),
                nullToEmpty(e.prevHashHex()), nullToEmpty(e.correlationId()), nullToEmpty(e.reversesEventId()),
                nullToEmpty(e.recordedAt())
        )).toList();
        return CsvWriter.write(header, rows);
    }

    /** Export format 4 is defined over SHA-384 (the trailer says {@code digest-sha384}), so the algorithm is fixed here. */
    private static byte[] sha384(byte[] data) {
        return Hashes.sha384(data);
    }

    private static Object nullToEmpty(Object v) { return v == null ? "" : v; }

    private String serializePayload(java.util.Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            return "";
        }
    }

    @GetMapping("/events/{id}")
    public ResponseEntity<AuditEventView> getEvent(@PathVariable UUID id) {
        AuditEventView event = auditApi.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("AuditEvent", id));
        return ResponseEntity.ok(event);
    }

    /** Most recently computed hash-chain integrity result (nightly job or a prior on-demand run). */
    @GetMapping("/chain/status")
    public ResponseEntity<ChainVerificationView> chainStatus() {
        return ResponseEntity.ok(auditApi.chainVerificationStatus());
    }

    /**
     * Triggers a full hash-chain verification scan on demand, rather than only unattended at
     * 03:30 nightly with results visible solely via {@code /actuator/health} — gives operators
     * a way to confirm integrity right now.
     */
    @PostMapping("/chain/verify")
    public ResponseEntity<ChainVerificationView> verifyChain() {
        return ResponseEntity.ok(auditApi.verifyChainNow());
    }

    /**
     * The evidence renewals of the audit trail, newest first, with the signed statement, signature and timestamp of
     * each, so an auditor can archive and check them outside Registerwerk.
     */
    @GetMapping("/evidence-renewals")
    public ResponseEntity<java.util.List<de.makibytes.registerwerk.audit.api.EvidenceRenewalView>> evidenceRenewals() {
        return ResponseEntity.ok(auditApi.evidenceRenewals());
    }

    /**
     * Verifies the chain and renews its evidence now, for example right before an algorithm is declared broken
     * (renewals also run on their own: monthly, and when the policy moves to other algorithms).
     */
    @PostMapping("/evidence-renewals")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    public ResponseEntity<de.makibytes.registerwerk.audit.api.EvidenceRenewalView> renewEvidence() {
        return ResponseEntity.ok(auditApi.renewEvidenceNow());
    }
}
