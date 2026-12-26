package de.makibytes.registerwerk.kyc.internal;

import de.makibytes.registerwerk.crypto.api.Hashes;
import de.makibytes.registerwerk.customer.api.Jurisdiction;
import de.makibytes.registerwerk.kyc.events.DocumentDeletedEvent;
import de.makibytes.registerwerk.kyc.events.DocumentUploadedEvent;
import de.makibytes.registerwerk.kyc.events.KycApprovedEvent;
import de.makibytes.registerwerk.kyc.events.KycJurisdictionApprovedEvent;
import de.makibytes.registerwerk.kyc.events.KycJurisdictionRejectedEvent;
import de.makibytes.registerwerk.kyc.events.KycRejectedEvent;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.shared.RegisterClock;
import de.makibytes.registerwerk.kyc.api.KycDocument;
import de.makibytes.registerwerk.kyc.api.KycDocumentContent;
import de.makibytes.registerwerk.kyc.api.KycDocumentContentRepository;
import de.makibytes.registerwerk.kyc.api.KycDocumentRepository;
import de.makibytes.registerwerk.kyc.api.S3DocumentStorageAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Manages KYC document storage with a tiered strategy:
 * small documents are stored inline in the database,
 * large documents are stored in S3.
 */
@Service
@Transactional
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    private static final String INLINE_STORAGE_REF = "inline";
    /** Documents ≤ 5 MB are stored inline. */
    private static final int MAX_INLINE_BYTES = 5 * 1024 * 1024;
    private static final Set<String> SUPPORTED_MIME_TYPES = Set.of(
            "application/pdf", "image/jpeg", "image/png", "image/tiff",
            "application/xml", "text/xml", "application/octet-stream");
    /** Evidence types whose validity is the point of the document: expiry must be captured (6-17). */
    static final Set<KycDocument.DocumentType> EXPIRY_REQUIRED = Set.of(
            KycDocument.DocumentType.PASSPORT,
            KycDocument.DocumentType.IDENTITY_DOCUMENT,
            KycDocument.DocumentType.COMMERCIAL_REGISTER,
            KycDocument.DocumentType.COMMERCIAL_REGISTER_EXTRACT,
            KycDocument.DocumentType.BENEFICIAL_OWNER_REGISTER_EXTRACT);

    private final KycDocumentRepository kycDocumentRepository;
    private final KycDocumentContentRepository kycDocumentContentRepository;
    private final S3DocumentStorageAdapter s3DocumentStorageAdapter;
    private final ApplicationEventPublisher eventPublisher;
    private final RegisterClock registerClock;

    public DocumentService(
            KycDocumentRepository kycDocumentRepository,
            KycDocumentContentRepository kycDocumentContentRepository,
            S3DocumentStorageAdapter s3DocumentStorageAdapter,
            ApplicationEventPublisher eventPublisher,
            RegisterClock registerClock) {
        this.kycDocumentRepository = kycDocumentRepository;
        this.kycDocumentContentRepository = kycDocumentContentRepository;
        this.s3DocumentStorageAdapter = s3DocumentStorageAdapter;
        this.eventPublisher = eventPublisher;
        this.registerClock = registerClock;
    }

    /**
     * Stores a KYC document. Small files are kept inline; large files go to S3.
     *
     * @param entityId   owning legal entity
     * @param content    raw bytes of the file
     * @param fileName   original file name
     * @param mimeType   MIME type
     * @param docType    document classification
     * @param uploadedBy ID of the uploading user
     * @param actorRole  role of the uploading user (for audit)
     * @param jurisdiction optional jurisdiction scope (null = universal)
     * @param issueDate  optional issue date of the document (not in the future)
     * @param expiresAt  expiry date; mandatory for {@link #EXPIRY_REQUIRED} types, must not be in the past
     * @param byCustomer whether a user of the company itself uploads (only those documents it may delete)
     * @return saved {@link KycDocument} metadata record
     */
    public KycDocument storeDocument(
            UUID entityId,
            byte[] content,
            String fileName,
            String mimeType,
            KycDocument.DocumentType docType,
            UUID uploadedBy,
            String actorRole,
            Jurisdiction jurisdiction,
            LocalDate issueDate,
            LocalDate expiresAt,
            boolean byCustomer) {

        LocalDate today = registerClock.today();
        if (docType != null && EXPIRY_REQUIRED.contains(docType) && expiresAt == null) {
            throw new IllegalArgumentException("expiresAt is required for document type " + docType
                    + " (identity and register evidence must carry its validity date)");
        }
        if (issueDate != null && issueDate.isAfter(today)) {
            throw new IllegalArgumentException("issueDate must not be in the future");
        }
        if (expiresAt != null && expiresAt.isBefore(today)) {
            throw new IllegalArgumentException("expiresAt is in the past: an expired document is not valid KYC evidence");
        }
        if (issueDate != null && expiresAt != null && !expiresAt.isAfter(issueDate)) {
            throw new IllegalArgumentException("expiresAt must be after issueDate");
        }
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("Document content must not be empty");
        }
        String safeMimeType = MediaType.parseMediaType(mimeType).toString();
        if (!SUPPORTED_MIME_TYPES.contains(safeMimeType)) {
            throw new IllegalArgumentException("Unsupported KYC document MIME type: " + safeMimeType);
        }
        String safeFileName = safeFileName(fileName);
        String contentHash = sha256Hex(content);

        KycDocument doc = new KycDocument();
        doc.setLegalEntityId(entityId);
        doc.setFileName(safeFileName);
        doc.setMimeType(safeMimeType);
        doc.setDocumentType(docType);
        doc.setContentHash(contentHash);
        doc.setSizeBytes((long) content.length);
        doc.setUploadedBy(uploadedBy);
        doc.setUploadedByCustomer(byCustomer);
        doc.setJurisdiction(jurisdiction);
        doc.setIssueDate(issueDate);
        doc.setExpiresAt(expiresAt);

        KycDocument saved;
        if (content.length <= MAX_INLINE_BYTES) {
            doc.setStorageRef(INLINE_STORAGE_REF);
            saved = kycDocumentRepository.save(doc);

            KycDocumentContent inline = new KycDocumentContent();
            inline.setId(saved.getId());
            inline.setContent(content);
            kycDocumentContentRepository.save(inline);

            log.info("Stored document inline: id={}, entity={}", saved.getId(), entityId);
        } else {
            String s3Key = "kyc/" + entityId + "/" + UUID.randomUUID() + "/" + safeFileName;
            doc.setStorageRef(s3Key);
            saved = kycDocumentRepository.save(doc);

            registerS3RollbackCleanup(s3Key);
            s3DocumentStorageAdapter.upload(s3Key, content, safeMimeType);

            log.info("Stored document in S3: id={}, key={}", saved.getId(), s3Key);
        }

        eventPublisher.publishEvent(new DocumentUploadedEvent(saved.getId(), uploadedBy, actorRole,
                documentUploadedDetails(entityId, docType, safeFileName, jurisdiction, issueDate, expiresAt)));
        return saved;
    }

    /**
     * Retrieves the raw bytes for a document, transparently from inline storage or S3.
     *
     * @param docId document ID
     * @return raw content bytes
     * @throws EntityNotFoundException if document not found
     */
    @Transactional(readOnly = true)
    public byte[] retrieveContent(UUID entityId, UUID docId) {
        KycDocument doc = kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(docId, entityId)
            .orElseThrow(() -> new EntityNotFoundException("KycDocument", docId));

        if (INLINE_STORAGE_REF.equals(doc.getStorageRef())) {
            KycDocumentContent content = kycDocumentContentRepository.findById(docId)
                .orElseThrow(() -> new EntityNotFoundException("KycDocumentContent", docId));
            return content.getContent();
        } else {
            return s3DocumentStorageAdapter.download(doc.getStorageRef());
        }
    }

    /**
     * Soft-deletes a document by setting its deletedAt timestamp.
     *
     * @param docId      document to delete
     * @param actorId    ID of the actor performing deletion
     * @param actorRole  role of the actor performing deletion (for audit)
     * @param byOperator whether the registry deletes; the company itself may only delete its own upload that no
     *                   decision has relied on
     */
    public void softDeleteDocument(UUID entityId, UUID docId, UUID actorId, String actorRole, boolean byOperator) {
        KycDocument doc = kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(docId, entityId)
            .orElseThrow(() -> new EntityNotFoundException("KycDocument", docId));
        if (!byOperator && !doc.isDeletableByCustomer()) {
            throw new InvalidStateTransitionException(doc.getReviewedAt() != null
                    ? "This document has been reviewed and is part of the compliance record. Upload a newer one instead."
                    : "This document was added by the registry and can only be removed by it.");
        }
        doc.setDeletedAt(Instant.now());
        kycDocumentRepository.save(doc);
        log.info("Soft-deleted document: id={}, by={}", docId, actorId);
        eventPublisher.publishEvent(new DocumentDeletedEvent(docId, actorId, actorRole,
                Map.of("entityId", doc.getLegalEntityId().toString())));
    }

    // ── Review marking ────────────────────────────────────────────────────────
    // Synchronous listeners: the mark commits or rolls back with the decision. A rejection leaves no record of its
    // own, so "reviewed" is stored on the document instead of being derived from the decisions.

    @EventListener
    public void onKycApproved(KycApprovedEvent event) {
        markReviewed(event.entityId(), null);
    }

    @EventListener
    public void onKycRejected(KycRejectedEvent event) {
        markReviewed(event.entityId(), null);
    }

    @EventListener
    public void onKycJurisdictionApproved(KycJurisdictionApprovedEvent event) {
        markReviewed(event.entityId(), jurisdictionOf(event.payload()));
    }

    @EventListener
    public void onKycJurisdictionRejected(KycJurisdictionRejectedEvent event) {
        markReviewed(event.entityId(), jurisdictionOf(event.payload()));
    }

    private static Jurisdiction jurisdictionOf(Map<String, Object> payload) {
        return Jurisdiction.valueOf(String.valueOf(payload.get("jurisdiction")));
    }

    /** A decision for one jurisdiction rests on that jurisdiction's documents and the universal ones. */
    private void markReviewed(UUID entityId, Jurisdiction jurisdiction) {
        Instant now = Instant.now();
        List<KycDocument> relied = kycDocumentRepository.findByLegalEntityIdAndDeletedAtIsNull(entityId).stream()
                .filter(doc -> doc.getReviewedAt() == null)
                .filter(doc -> jurisdiction == null || doc.getJurisdiction() == null
                        || doc.getJurisdiction() == jurisdiction)
                .toList();
        relied.forEach(doc -> doc.setReviewedAt(now));
        kycDocumentRepository.saveAll(relied);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static Map<String, Object> documentUploadedDetails(UUID entityId, KycDocument.DocumentType docType,
            String fileName, Jurisdiction jurisdiction, LocalDate issueDate, LocalDate expiresAt) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("entityId", entityId.toString());
        details.put("documentType", docType.name());
        details.put("fileName", fileName);
        if (jurisdiction != null) details.put("jurisdiction", jurisdiction.name());
        if (issueDate != null) details.put("issueDate", issueDate.toString());
        if (expiresAt != null) details.put("expiresAt", expiresAt.toString());
        return details;
    }

    private static String sha256Hex(byte[] input) {
        return Hashes.sha256Hex(input);
    }

    private static String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "document";
        }
        String normalized = fileName.replace('\\', '/')
                .replace("\0", "")
                .replace("\r", "")
                .replace("\n", "");
        int lastSlash = normalized.lastIndexOf('/');
        String name = (lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized).trim();
        if (name.isBlank()) {
            return "document";
        }
        return name.length() <= 500 ? name : name.substring(0, 500);
    }

    private void registerS3RollbackCleanup(String s3Key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try {
                        s3DocumentStorageAdapter.delete(s3Key);
                    } catch (RuntimeException cleanupFailure) {
                        log.error("Could not remove orphaned S3 document after transaction rollback: key={}",
                                s3Key, cleanupFailure);
                    }
                }
            }
        });
    }
}
