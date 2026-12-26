package de.makibytes.registerwerk.unit;

import de.makibytes.registerwerk.kyc.internal.DocumentService;
import de.makibytes.registerwerk.kyc.api.KycDocument;
import de.makibytes.registerwerk.kyc.api.KycDocumentContent;
import de.makibytes.registerwerk.kyc.api.KycDocumentContentRepository;
import de.makibytes.registerwerk.kyc.api.KycDocumentRepository;
import de.makibytes.registerwerk.kyc.api.S3DocumentStorageAdapter;
import de.makibytes.registerwerk.kyc.events.DocumentDeletedEvent;
import de.makibytes.registerwerk.kyc.events.DocumentUploadedEvent;
import de.makibytes.registerwerk.kyc.events.KycJurisdictionRejectedEvent;
import de.makibytes.registerwerk.kyc.events.KycRejectedEvent;
import de.makibytes.registerwerk.customer.api.Jurisdiction;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import de.makibytes.registerwerk.shared.RegisterClock;
import de.makibytes.registerwerk.shared.TestRegisterClock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
@DisplayName("DocumentService unit tests")
class DocumentServiceTest {

    @Mock
    private KycDocumentRepository kycDocumentRepository;

    @Mock
    private KycDocumentContentRepository kycDocumentContentRepository;

    @Mock
    private S3DocumentStorageAdapter s3DocumentStorageAdapter;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Spy
    private RegisterClock registerClock = TestRegisterClock.systemDefault();

    @InjectMocks
    private DocumentService documentService;

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static final int FOUR_MB  = 4 * 1024 * 1024;
    private static final int SIX_MB   = 6 * 1024 * 1024;

    private byte[] generateBytes(int size) {
        byte[] bytes = new byte[size];
        Arrays.fill(bytes, (byte) 'X');
        return bytes;
    }

    private static String sha256Hex(byte[] input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private KycDocument savedDocWith(UUID id, String storageRef) {
        KycDocument doc = new KycDocument();
        doc.setId(id);
        doc.setStorageRef(storageRef);
        doc.setMimeType("application/pdf");
        doc.setFileName("test.pdf");
        doc.setLegalEntityId(UUID.randomUUID());
        return doc;
    }

    // ── storeDocument ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("storeDocument should store content inline when file is below 5 MB threshold (4 MB)")
    void storeDocument_shouldStoreInlineWhenBelowThreshold() {
        byte[] content = generateBytes(FOUR_MB);
        UUID entityId = UUID.randomUUID();
        UUID uploadedBy = UUID.randomUUID();
        UUID docId = UUID.randomUUID();

        when(kycDocumentRepository.save(any())).thenAnswer(inv -> {
            KycDocument d = inv.getArgument(0);
            d.setId(docId);
            return d;
        });
        when(kycDocumentContentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        KycDocument result = documentService.storeDocument(
            entityId, content, "report.pdf", "application/pdf",
            KycDocument.DocumentType.ANNUAL_REPORT, uploadedBy, "REGISTRY_ADMIN", null, null, null, false);

        assertThat(result.getStorageRef()).isEqualTo("inline");
        verify(kycDocumentContentRepository).save(any(KycDocumentContent.class));
        verify(s3DocumentStorageAdapter, never()).upload(any(), any(), any());
    }

    @Test
    @DisplayName("storeDocument should upload to S3 when file exceeds 5 MB threshold (6 MB)")
    void storeDocument_shouldUploadToS3WhenAboveThreshold() {
        byte[] content = generateBytes(SIX_MB);
        UUID entityId = UUID.randomUUID();
        UUID uploadedBy = UUID.randomUUID();
        UUID docId = UUID.randomUUID();

        when(kycDocumentRepository.save(any())).thenAnswer(inv -> {
            KycDocument d = inv.getArgument(0);
            d.setId(docId);
            return d;
        });

        KycDocument result = documentService.storeDocument(
            entityId, content, "large.pdf", "application/pdf",
            KycDocument.DocumentType.COMMERCIAL_REGISTER, uploadedBy, "REGISTRY_ADMIN",
            null, null, java.time.LocalDate.now().plusYears(1), false);

        assertThat(result.getStorageRef()).isNotEqualTo("inline").contains("kyc/");
        verify(s3DocumentStorageAdapter).upload(any(), eq(content), eq("application/pdf"));
        verify(kycDocumentContentRepository, never()).save(any());
    }

    @Test
    @DisplayName("storeDocument should compute and set the SHA-256 hash of the content")
    void storeDocument_shouldComputeSha256Hash() {
        byte[] content = "hello world".getBytes(StandardCharsets.UTF_8);
        String expectedHash = sha256Hex(content);
        UUID entityId = UUID.randomUUID();

        when(kycDocumentRepository.save(any())).thenAnswer(inv -> {
            KycDocument d = inv.getArgument(0);
            d.setId(UUID.randomUUID());
            return d;
        });
        when(kycDocumentContentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        KycDocument result = documentService.storeDocument(
            entityId, content, "small.bin", "application/octet-stream",
            KycDocument.DocumentType.OTHER, UUID.randomUUID(), "REGISTRY_ADMIN", null, null, null, false);

        assertThat(result.getContentHash()).isEqualTo(expectedHash);
    }

    @Test
    void storeDocument_sanitizesFileName() {
        when(kycDocumentRepository.save(any())).thenAnswer(inv -> {
            KycDocument document = inv.getArgument(0);
            document.setId(UUID.randomUUID());
            return document;
        });

        KycDocument result = documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "../secret\r\n.pdf", "application/pdf",
                KycDocument.DocumentType.OTHER, UUID.randomUUID(), "REGISTRY_ADMIN", null, null, null, false);

        assertThat(result.getFileName()).isEqualTo("secret.pdf");
    }

    @Test
    void storeDocument_rejectsMimeTypesForbiddenBySchema() {
        assertThatThrownBy(() -> documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "payload.html", "text/html",
                KycDocument.DocumentType.OTHER, UUID.randomUUID(), "REGISTRY_ADMIN", null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported KYC document MIME type", false);
    }

    // ── retrieveContent ───────────────────────────────────────────────────────

    @Test
    @DisplayName("retrieveContent should fetch bytes from inline store when storageRef is 'inline'")
    void retrieveContent_shouldFetchFromInlineStore() {
        UUID docId = UUID.randomUUID();
        byte[] expected = "inline content".getBytes(StandardCharsets.UTF_8);

        KycDocument doc = savedDocWith(docId, "inline");
        KycDocumentContent contentEntity = new KycDocumentContent();
        contentEntity.setId(docId);
        contentEntity.setContent(expected);

        when(kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(docId, doc.getLegalEntityId()))
                .thenReturn(Optional.of(doc));
        when(kycDocumentContentRepository.findById(docId)).thenReturn(Optional.of(contentEntity));

        byte[] result = documentService.retrieveContent(doc.getLegalEntityId(), docId);

        assertThat(result).isEqualTo(expected);
        verify(s3DocumentStorageAdapter, never()).download(any());
    }

    @Test
    @DisplayName("retrieveContent should delegate to S3 when storageRef is not 'inline'")
    void retrieveContent_shouldFetchFromS3WhenStorageRefNotInline() {
        UUID docId = UUID.randomUUID();
        String s3Key = "kyc/entity-id/uuid/file.pdf";
        byte[] s3Content = "s3 bytes".getBytes(StandardCharsets.UTF_8);

        KycDocument doc = savedDocWith(docId, s3Key);
        when(kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(docId, doc.getLegalEntityId()))
                .thenReturn(Optional.of(doc));
        when(s3DocumentStorageAdapter.download(s3Key)).thenReturn(s3Content);

        byte[] result = documentService.retrieveContent(doc.getLegalEntityId(), docId);

        assertThat(result).isEqualTo(s3Content);
        verify(s3DocumentStorageAdapter).download(s3Key);
        verify(kycDocumentContentRepository, never()).findById(any());
    }

    @Test
    void retrieveContent_doesNotReturnDocumentFromAnotherEntity() {
        UUID entityId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        when(kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(documentId, entityId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> documentService.retrieveContent(entityId, documentId))
                .isInstanceOf(EntityNotFoundException.class);
    }

    // ── softDeleteDocument ────────────────────────────────────────────────────

    @Test
    @DisplayName("softDeleteDocument should set deletedAt on the document record")
    void softDeleteDocument_shouldSetDeletedAt() {
        UUID docId = UUID.randomUUID();
        KycDocument doc = savedDocWith(docId, "inline");

        when(kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(docId, doc.getLegalEntityId()))
                .thenReturn(Optional.of(doc));
        when(kycDocumentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        documentService.softDeleteDocument(doc.getLegalEntityId(), docId, UUID.randomUUID(), "REGISTRY_ADMIN", true);

        assertThat(doc.getDeletedAt()).isNotNull();
        assertThat(doc.isDeleted()).isTrue();
        verify(kycDocumentRepository).save(doc);
    }

    // ── audit events (a) ───────────────────────────────────────────

    @Test
    @DisplayName("storeDocument publishes a DocumentUploadedEvent")
    void storeDocument_publishesUploadedEvent() {
        UUID entityId = UUID.randomUUID();
        UUID uploadedBy = UUID.randomUUID();
        when(kycDocumentRepository.save(any())).thenAnswer(inv -> {
            KycDocument d = inv.getArgument(0);
            d.setId(UUID.randomUUID());
            return d;
        });
        when(kycDocumentContentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        documentService.storeDocument(entityId, "hi".getBytes(StandardCharsets.UTF_8), "a.bin", "application/octet-stream",
                KycDocument.DocumentType.OTHER, uploadedBy, "COMPANY_ADMIN", null, null, null, false);

        ArgumentCaptor<DocumentUploadedEvent> captor = ArgumentCaptor.forClass(DocumentUploadedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(uploadedBy);
        assertThat(captor.getValue().actorRole()).isEqualTo("COMPANY_ADMIN");
    }

    @Test
    @DisplayName("6-17: a passport upload without expiresAt is refused (expiry was never captured before)")
    void storeDocument_passportRequiresExpiry() {
        assertThatThrownBy(() -> documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "p.pdf", "application/pdf",
                KycDocument.DocumentType.PASSPORT, UUID.randomUUID(), "COMPANY_ADMIN", null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expiresAt is required");
    }

    @Test
    @DisplayName("6-17: an already expired document and an issue date after the expiry are refused")
    void storeDocument_rejectsExpiredAndInconsistentDates() {
        java.time.LocalDate today = java.time.LocalDate.now();
        assertThatThrownBy(() -> documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "p.pdf", "application/pdf",
                KycDocument.DocumentType.PASSPORT, UUID.randomUUID(), "COMPANY_ADMIN", null, null, today.minusDays(1), false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("in the past");
        assertThatThrownBy(() -> documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "p.pdf", "application/pdf",
                KycDocument.DocumentType.OTHER, UUID.randomUUID(), "COMPANY_ADMIN", null, today.plusDays(1), null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("issueDate");
        assertThatThrownBy(() -> documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "p.pdf", "application/pdf",
                KycDocument.DocumentType.OTHER, UUID.randomUUID(), "COMPANY_ADMIN", null,
                today.minusDays(1), today.minusDays(2), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("6-17: issue date, expiry and jurisdiction are persisted and audited")
    void storeDocument_persistsValidityDates() {
        java.time.LocalDate today = java.time.LocalDate.now();
        when(kycDocumentRepository.save(any())).thenAnswer(inv -> {
            KycDocument d = inv.getArgument(0);
            d.setId(UUID.randomUUID());
            return d;
        });
        when(kycDocumentContentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        KycDocument saved = documentService.storeDocument(
                UUID.randomUUID(), new byte[] {1}, "p.pdf", "application/pdf",
                KycDocument.DocumentType.PASSPORT, UUID.randomUUID(), "COMPANY_ADMIN",
                de.makibytes.registerwerk.customer.api.Jurisdiction.LU_CSSF, today.minusYears(1), today.plusYears(2), false);

        assertThat(saved.getIssueDate()).isEqualTo(today.minusYears(1));
        assertThat(saved.getExpiresAt()).isEqualTo(today.plusYears(2));
        assertThat(saved.getJurisdiction()).isEqualTo(de.makibytes.registerwerk.customer.api.Jurisdiction.LU_CSSF);
        ArgumentCaptor<DocumentUploadedEvent> captor = ArgumentCaptor.forClass(DocumentUploadedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().payload()).containsEntry("expiresAt", today.plusYears(2).toString());
    }

    @Test
    @DisplayName("softDeleteDocument publishes a DocumentDeletedEvent")
    void softDeleteDocument_publishesDeletedEvent() {
        UUID docId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        KycDocument doc = savedDocWith(docId, "inline");
        when(kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(docId, doc.getLegalEntityId()))
                .thenReturn(Optional.of(doc));
        when(kycDocumentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        documentService.softDeleteDocument(doc.getLegalEntityId(), docId, actorId, "REGISTRY_ADMIN", true);

        ArgumentCaptor<DocumentDeletedEvent> captor = ArgumentCaptor.forClass(DocumentDeletedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().documentId()).isEqualTo(docId);
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
    }

    // ── deletion by the company itself ───────────────────────────────────────

    private KycDocument companyUpload() {
        KycDocument doc = savedDocWith(UUID.randomUUID(), "inline");
        doc.setUploadedByCustomer(true);
        return doc;
    }

    private void given(KycDocument doc) {
        when(kycDocumentRepository.findByIdAndLegalEntityIdAndDeletedAtIsNull(doc.getId(), doc.getLegalEntityId()))
                .thenReturn(Optional.of(doc));
    }

    private void deleteAsCompany(KycDocument doc) {
        documentService.softDeleteDocument(doc.getLegalEntityId(), doc.getId(), UUID.randomUUID(), "COMPANY_ADMIN", false);
    }

    @Test
    @DisplayName("a company may delete its own upload while no decision has relied on it")
    void companyDeletesUnreviewedUpload() {
        KycDocument doc = companyUpload();
        given(doc);

        deleteAsCompany(doc);

        assertThat(doc.isDeleted()).isTrue();
        verify(kycDocumentRepository).save(doc);
    }

    @Test
    @DisplayName("a company cannot delete a document a decision has relied on")
    void companyCannotDeleteReviewedDocument() {
        KycDocument doc = companyUpload();
        doc.setReviewedAt(Instant.now());
        given(doc);

        assertThatThrownBy(() -> deleteAsCompany(doc)).isInstanceOf(InvalidStateTransitionException.class);
        assertThat(doc.isDeleted()).isFalse();
        verify(kycDocumentRepository, never()).save(any());
    }

    @Test
    @DisplayName("a company cannot delete a document the registry added for it")
    void companyCannotDeleteRegistryDocument() {
        KycDocument doc = savedDocWith(UUID.randomUUID(), "inline");
        given(doc);

        assertThatThrownBy(() -> deleteAsCompany(doc)).isInstanceOf(InvalidStateTransitionException.class);
        assertThat(doc.isDeleted()).isFalse();
    }

    @Test
    @DisplayName("every KYC decision, a rejection too, marks the documents it was taken on as reviewed")
    void decisionsMarkDocumentsReviewed() {
        UUID entityId = UUID.randomUUID();
        KycDocument universal = companyUpload();
        KycDocument german = companyUpload();
        german.setJurisdiction(Jurisdiction.DE_EWPG);
        KycDocument other = companyUpload();
        other.setJurisdiction(Jurisdiction.values()[1]);
        when(kycDocumentRepository.findByLegalEntityIdAndDeletedAtIsNull(entityId))
                .thenReturn(List.of(universal, german, other));

        documentService.onKycJurisdictionRejected(new KycJurisdictionRejectedEvent(entityId, UUID.randomUUID(), null,
                Map.of("jurisdiction", Jurisdiction.DE_EWPG.name())));

        assertThat(universal.getReviewedAt()).isNotNull();
        assertThat(german.getReviewedAt()).isNotNull();
        assertThat(other.getReviewedAt()).isNull();

        documentService.onKycRejected(new KycRejectedEvent(entityId, UUID.randomUUID(), null, Map.of()));

        assertThat(other.getReviewedAt()).isNotNull();
    }
}
