package de.makibytes.registerwerk.registerstatement.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetDocumentRepository;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.EntryType;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.kyc.api.HolderBlockRepository;
import de.makibytes.registerwerk.kyc.api.JurisdictionRequirementConfig;
import de.makibytes.registerwerk.kyc.api.RegisterDocumentProfile;
import de.makibytes.registerwerk.notification.api.EmailPort;
import de.makibytes.registerwerk.registerstatement.api.DeliveryStatus;
import de.makibytes.registerwerk.registerstatement.api.RegisterStatement;
import de.makibytes.registerwerk.registerstatement.api.RegisterStatementRepository;
import de.makibytes.registerwerk.registerstatement.api.StatementTrigger;
import de.makibytes.registerwerk.registerstatement.events.RegisterStatementIssuedEvent;
import de.makibytes.registerwerk.crypto.api.DocumentSigner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("RegisterStatementService §19 eligibility and delivery")
class RegisterStatementServiceTest {

    private static final RegisterDocumentProfile TEST_PROFILE = new RegisterDocumentProfile(
            "REGISTERAUSZUG", "Registerauszug",
            "Register statement pursuant to § 19 eWpG (Gesetz über elektronische Wertpapiere)", null, true);

    private final RegisterStatementRepository statementRepository = mock(RegisterStatementRepository.class);
    private final AssetHolderRepository holderRepository = mock(AssetHolderRepository.class);
    private final AssetRepository assetRepository = mock(AssetRepository.class);
    private final LegalEntityRepository entityRepository = mock(LegalEntityRepository.class);
    private final AppUserRepository userRepository = mock(AppUserRepository.class);
    private final HolderBlockRepository blockRepository = mock(HolderBlockRepository.class);
    private final AssetBondTermsRepository bondTermsRepository = mock(AssetBondTermsRepository.class);
    private final AssetDocumentRepository documentRepository = mock(AssetDocumentRepository.class);
    private final JurisdictionRequirementConfig jurisdictionConfig = mock(JurisdictionRequirementConfig.class);
    private final EmailPort emailPort = mock(EmailPort.class);
    private final DocumentSigner signingService = mock(DocumentSigner.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final de.makibytes.registerwerk.finality.api.FinalityGate finalityGate =
            mock(de.makibytes.registerwerk.finality.api.FinalityGate.class);

    private RegisterStatementService newService() {
        return new RegisterStatementService(statementRepository, holderRepository, assetRepository,
                entityRepository, userRepository, blockRepository, bondTermsRepository, documentRepository,
                jurisdictionConfig, emailPort, signingService, eventPublisher, finalityGate, "Test Registry", "DE");
    }

    /** What JPA does on save: a new row gets its id. */
    private static RegisterStatement saved(org.mockito.invocation.InvocationOnMock invocation) {
        RegisterStatement statement = invocation.getArgument(0);
        if (statement.getId() == null) {
            ReflectionTestUtils.setField(statement, "id", UUID.randomUUID());
        }
        return statement;
    }

    private static String textOf(byte[] pdf) {
        try (org.apache.pdfbox.pdmodel.PDDocument document = org.apache.pdfbox.Loader.loadPDF(pdf)) {
            return new org.apache.pdfbox.text.PDFTextStripper().getText(document);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private AssetHolder holder(EntryType entryType, boolean consumer) {
        AssetHolder h = new AssetHolder();
        h.setId(UUID.randomUUID());
        h.setAssetId(UUID.randomUUID());
        h.setInvestorId(UUID.randomUUID());
        h.setWalletAddress("0x1234567890abcdef");
        h.setNominalAmount(new BigDecimal("100"));
        h.setEntryType(entryType);
        h.setIsConsumer(consumer);
        h.setHolderReference("RW-REF-0001");
        return h;
    }

    private void wireSupportingData(AssetHolder h) {
        Asset asset = new Asset();
        asset.setEntryType(h.getEntryType());
        // name/isin via reflection-free setters
        asset.setName("Test Bond 2026");
        LegalEntity investor = new LegalEntity();
        investor.setId(h.getInvestorId());
        when(assetRepository.findById(h.getAssetId())).thenReturn(Optional.of(asset));
        when(entityRepository.findById(h.getInvestorId())).thenReturn(Optional.of(investor));
        AppUser user = new AppUser();
        user.setEmail("investor@example.com");
        lenient().when(userRepository.findByLegalEntityIdOrderByFullNameAscEmailAsc(h.getInvestorId()))
                .thenReturn(List.of(user));
        when(statementRepository.save(any(RegisterStatement.class))).thenAnswer(RegisterStatementServiceTest::saved);
        stubDocumentProfile();
    }

    /**
     * The document-context lookups run unconditionally once a holder passes the
     * eligibility gate — stub them broadly (lenient, since not every test path
     * reaches {@code buildContext}) so tests only need to override what they
     * specifically care about.
     */
    private void stubDocumentProfile() {
        lenient().when(jurisdictionConfig.resolveRegisterDocumentProfile(any(), anyBoolean()))
                .thenReturn(TEST_PROFILE);
    }

    @Test
    @DisplayName("collective-entry holder is never eligible for §19(2) statements")
    void collectiveEntryNotEligible() {
        AssetHolder h = holder(EntryType.COLLECTIVE, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));

        Optional<RegisterStatement> result =
                newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        assertThat(result).isEmpty();
        verify(statementRepository, never()).save(any());
    }

    @Test
    @DisplayName("single-entry non-consumer is not owed periodic statements")
    void singleEntryNonConsumerNotEligibleForPeriodic() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, false);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));

        Optional<RegisterStatement> result =
                newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        assertThat(result).isEmpty();
        verify(statementRepository, never()).save(any());
    }

    @Test
    @DisplayName("single-entry consumer receives a delivered annual statement")
    void singleEntryConsumerEligible() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);

        Optional<RegisterStatement> result =
                newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        assertThat(result).isPresent();
        assertThat(result.get().getDeliveryStatus()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(result.get().getContentHash()).startsWith("0x");
    }

    @Test
    @DisplayName("a chain-derived holder's issuance is gated: FinalityGate.require is called with REGISTER_STATEMENT_ISSUE")
    void chainDerivedHolder_callsFinalityGate() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        h.setChainDerived(true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);

        newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        verify(finalityGate).require(
                de.makibytes.registerwerk.finality.api.GatedOperation.REGISTER_STATEMENT_ISSUE,
                h.getAssetId(), null, de.makibytes.registerwerk.finality.api.FinalityLevel.FINALIZED);
    }

    @Test
    @DisplayName("a non-chain-derived (manually maintained) holder's issuance never consults the gate")
    void nonChainDerivedHolder_neverCallsFinalityGate() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true); // chainDerived defaults to false
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);

        newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        verify(finalityGate, never()).require(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a FinalityGate rejection propagates and the statement is never persisted")
    void financeGateBlocked_propagatesAndSkipsPersistence() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        h.setChainDerived(true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        org.mockito.Mockito.doThrow(new de.makibytes.registerwerk.finality.api.FinalityNotReachedException(
                        new de.makibytes.registerwerk.finality.api.FinalityDecision.Blocked(
                                de.makibytes.registerwerk.finality.api.GatedOperation.REGISTER_STATEMENT_ISSUE,
                                h.getAssetId(), de.makibytes.registerwerk.finality.api.FinalityLevel.FINALIZED,
                                de.makibytes.registerwerk.finality.api.FinalityLevel.SAFE,
                                de.makibytes.registerwerk.finality.api.FinalityDecision.Blocked.Reason.BELOW_REQUIRED,
                                "not yet final")))
                .when(finalityGate).require(any(), any(), any(), any());

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL))
                .isInstanceOf(de.makibytes.registerwerk.finality.api.FinalityNotReachedException.class);

        verify(statementRepository, never()).save(any());
    }

    @Test
    @DisplayName("on-demand statement is allowed for a single-entry non-consumer (§19(1))")
    void onDemandAllowedForNonConsumer() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, false);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);

        Optional<RegisterStatement> result = newService().issueOnDemand(h.getId());

        assertThat(result).isPresent();
        assertThat(result.get().getTrigger()).isEqualTo(StatementTrigger.ON_DEMAND);
    }

    @Test
    @DisplayName("failed e-mail delivery is recorded as FAILED, not thrown")
    void deliveryFailureRecorded() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(false);

        Optional<RegisterStatement> result =
                newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        assertThat(result).isPresent();
        assertThat(result.get().getDeliveryStatus()).isEqualTo(DeliveryStatus.FAILED);
    }

    @Test
    @DisplayName("retry re-renders from statement.issuedAt, not current time — same hash required for re-delivery")
    void retryUsesOriginalIssuedDate() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);

        // Use the same objects for both the pre-computed hash and the mocked repositories,
        // so the render() calls inside retryFailedDeliveries() produce identical bytes.
        Asset asset = new Asset();
        asset.setName("Test Bond 2026");
        asset.setEntryType(EntryType.INDIVIDUAL);
        LegalEntity investor = new LegalEntity();
        investor.setId(h.getInvestorId());
        AppUser user = new AppUser();
        user.setEmail("investor@example.com");

        Instant issuedAt = Instant.parse("2026-01-10T09:00:00Z");
        java.time.LocalDate issuedDate = issuedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate();

        // Compute the content hash exactly as RegisterStatementService.contentKey() does:
        // issuedDate | trigger | registryName | docType | jurisdiction | assetName | isin |
        // holderEntryType | investorEntityNumber | issuerEntityNumber | holderReference |
        // nominalAmount | walletAddress | thirdPartyRights | disposalRestrictions |
        // legalCapacityNote | bondTermsFingerprint | termSheetHash (no active Sperrvermerke here).
        String key = String.join("|",
                issuedDate.toString(), StatementTrigger.ANNUAL.name(), "Test Registry",
                TEST_PROFILE.docType(), "", "Test Bond 2026", "", EntryType.INDIVIDUAL.name(),
                "", "", "RW-REF-0001", "100", "0x1234567890abcdef", "", "", "", "", "");
        String contentHash = sha256Hex(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        RegisterStatement failed = new RegisterStatement();
        ReflectionTestUtils.setField(failed, "id", UUID.randomUUID());   // a stored row
        failed.setIssuedAt(issuedAt);
        failed.setHolderId(h.getId());
        failed.setAssetId(h.getAssetId());
        failed.setInvestorId(h.getInvestorId());
        failed.setTrigger(StatementTrigger.ANNUAL);
        failed.setNominalAmount(h.getNominalAmount());
        failed.setWalletAddress(h.getWalletAddress());
        failed.setHolderReference(h.getHolderReference());
        failed.setDeliveryStatus(DeliveryStatus.FAILED);
        failed.setContentHash(contentHash);

        when(statementRepository.findByDeliveryStatus(DeliveryStatus.FAILED)).thenReturn(List.of(failed));
        when(assetRepository.findById(h.getAssetId())).thenReturn(Optional.of(asset));
        when(entityRepository.findById(h.getInvestorId())).thenReturn(Optional.of(investor));
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        when(userRepository.findByLegalEntityIdOrderByFullNameAscEmailAsc(h.getInvestorId()))
                .thenReturn(List.of(user));
        when(statementRepository.save(any(RegisterStatement.class))).thenAnswer(RegisterStatementServiceTest::saved);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);
        stubDocumentProfile();

        newService().retryFailedDeliveries();

        verify(emailPort).sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString());
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
            return "0x" + java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("no deliverable e-mail yields FAILED with a clear error")
    void noEmailYieldsFailed() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        Asset asset = new Asset();
        asset.setName("Test Bond");
        LegalEntity investor = new LegalEntity();
        when(assetRepository.findById(h.getAssetId())).thenReturn(Optional.of(asset));
        when(entityRepository.findById(h.getInvestorId())).thenReturn(Optional.of(investor));
        when(userRepository.findByLegalEntityIdOrderByFullNameAscEmailAsc(h.getInvestorId()))
                .thenReturn(List.of());
        when(statementRepository.save(any(RegisterStatement.class))).thenAnswer(RegisterStatementServiceTest::saved);
        stubDocumentProfile();

        Optional<RegisterStatement> result =
                newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        assertThat(result).isPresent();
        assertThat(result.get().getDeliveryStatus()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(result.get().getDeliveryError()).contains("No deliverable e-mail");
        verify(emailPort, never()).sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString());
    }

    private void wireUsers(AssetHolder h, AppUser... users) {
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        Asset asset = new Asset();
        asset.setName("Test Bond");
        when(assetRepository.findById(h.getAssetId())).thenReturn(Optional.of(asset));
        LegalEntity investorEntity = new LegalEntity();
        investorEntity.setId(h.getInvestorId());
        when(entityRepository.findById(h.getInvestorId())).thenReturn(Optional.of(investorEntity));
        when(userRepository.findByLegalEntityIdOrderByFullNameAscEmailAsc(h.getInvestorId()))
                .thenReturn(List.of(users));
        when(statementRepository.save(any(RegisterStatement.class))).thenAnswer(RegisterStatementServiceTest::saved);
        stubDocumentProfile();
    }

    @Test
    @DisplayName("T3-14: statement to an erased holder is FAILED (no lawful channel), not DELIVERED, and raises an alert event")
    void statementToErasedHolderIsFailedNotDelivered() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        AppUser erased = new AppUser();
        erased.setEmail("erased-" + UUID.randomUUID() + "@erased.invalid");
        erased.setEnabled(false);
        wireUsers(h, erased);

        Optional<RegisterStatement> result = newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        assertThat(result).isPresent();
        assertThat(result.get().getDeliveryStatus()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(result.get().getDeliveryErrorCode()).isEqualTo("NO_LAWFUL_CHANNEL");
        assertThat(result.get().getDeliveryError()).contains("erasure");
        verify(emailPort, never()).sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString());
        verify(eventPublisher).publishEvent(any(
                de.makibytes.registerwerk.registerstatement.events.RegisterStatementDeliveryFailedEvent.class));
    }

    @Test
    @DisplayName("T3-14: a disabled user's address is ignored even when another (enabled) user exists")
    void disabledUserEmailIgnored() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        AppUser disabled = new AppUser();
        disabled.setEmail("first@example.com");
        disabled.setEnabled(false);
        AppUser enabled = new AppUser();
        enabled.setEmail("second@example.com");
        enabled.setEnabled(true);
        wireUsers(h, disabled, enabled);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString())).thenReturn(true);

        newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        verify(emailPort).sendHtmlWithPdf(eq("second@example.com"), anyString(), anyString(), any(), any(), anyString());
        assertThat(RegisterStatementService.resolveEmail(List.of(disabled))).isNull();
    }

    @Test
    @DisplayName("T3-14: retry skips statements that failed for lack of a lawful channel")
    void retrySkipsNoLawfulChannel() {
        RegisterStatement failed = new RegisterStatement();
        failed.setDeliveryStatus(DeliveryStatus.FAILED);
        failed.setDeliveryErrorCode("NO_LAWFUL_CHANNEL");
        when(statementRepository.findByDeliveryStatus(DeliveryStatus.FAILED)).thenReturn(List.of(failed));

        newService().retryFailedDeliveries();

        verify(assetRepository, never()).findById(any());
        verify(emailPort, never()).sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString());
    }

    @Test
    @DisplayName("T3-07: no statement is issued for an asset whose register was transferred out")
    void annualStatementSkipsTransferredOut() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        Asset asset = new Asset();
        asset.setStatus(de.makibytes.registerwerk.asset.api.AssetStatus.TRANSFERRED_OUT);
        when(assetRepository.findById(h.getAssetId())).thenReturn(Optional.of(asset));
        when(entityRepository.findById(h.getInvestorId())).thenReturn(Optional.of(new LegalEntity()));

        assertThat(newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL)).isEmpty();
        verify(statementRepository, never()).save(any());
    }

    @Test
    @DisplayName("renderForDownload logs an ON_DEMAND statement and dedupes same-day repeat downloads of the same content")
    void renderForDownloadLogsAndDedupesSameDay() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, false);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(statementRepository.findByHolderIdOrderByIssuedAtDesc(h.getId())).thenReturn(List.of());

        Optional<byte[]> first = newService().renderForDownload(h.getId());
        assertThat(first).isPresent();
        ArgumentCaptor<RegisterStatement> savedRow = ArgumentCaptor.forClass(RegisterStatement.class);
        verify(statementRepository, times(1)).save(savedRow.capture());
        RegisterStatement issuedToday = savedRow.getValue();
        assertThat(textOf(first.get())).contains(issuedToday.getId().toString()).contains(issuedToday.getContentHash());

        // The row saved by the first call now exists, issued "today".
        when(statementRepository.findByHolderIdOrderByIssuedAtDesc(h.getId())).thenReturn(List.of(issuedToday));

        Optional<byte[]> second = newService().renderForDownload(h.getId());
        assertThat(second).isPresent();
        // Still only ever saved once — the same-day repeat download is deduped, not re-logged, and prints that row.
        verify(statementRepository, times(1)).save(any(RegisterStatement.class));
        assertThat(textOf(second.get())).contains(issuedToday.getId().toString());

        // Changed register content the same day is a new disclosure: a new row with its own number.
        h.setNominalAmount(new BigDecimal("250"));
        Optional<byte[]> third = newService().renderForDownload(h.getId());
        verify(statementRepository, times(2)).save(any(RegisterStatement.class));
        assertThat(textOf(third.orElseThrow())).doesNotContain(issuedToday.getId().toString());
    }

    @Test
    @DisplayName("an issued statement prints its number, content digest and signature; the register confirms exactly that pair")
    void printedVerificationMatchesTheRegister() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(signingService.isConfigured()).thenReturn(true);
        when(signingService.claim()).thenReturn("PAdES-B-T, ECDSA P-384");
        when(signingService.signPdf(any(), anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString())).thenReturn(true);

        RegisterStatement statement = newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow();

        ArgumentCaptor<byte[]> pdf = ArgumentCaptor.forClass(byte[].class);
        verify(emailPort).sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), pdf.capture(), anyString());
        String text = textOf(pdf.getValue());
        assertThat(text).contains("Prüfnummer").contains(statement.getId().toString())
                .contains(statement.getContentHash()).contains("PAdES-B-T, ECDSA P-384")
                .contains("/api/v1/public/register-statements/");

        when(statementRepository.findById(statement.getId())).thenReturn(Optional.of(statement));
        String hex = statement.getContentHash().substring(2);
        RegisterStatementService service = newService();
        assertThat(service.verify(statement.getId(), statement.getContentHash())).contains(statement);
        assertThat(service.verify(statement.getId(), hex.toUpperCase())).as("bare, any case").contains(statement);
        assertThat(service.verify(statement.getId(), "sha256:" + hex)).contains(statement);
        assertThat(service.verify(statement.getId(), "0x" + "0".repeat(64))).isEmpty();
        assertThat(service.verify(statement.getId(), "not a digest")).isEmpty();
        assertThat(service.verify(UUID.randomUUID(), statement.getContentHash())).isEmpty();
        assertThat(service.verify(null, statement.getContentHash())).isEmpty();
    }

    @Test
    @DisplayName("renderForDownload for a COLLECTIVE holder yields a non-statutory holding confirmation, still logged")
    void renderForDownloadCollectiveYieldsHoldingConfirmation() {
        AssetHolder h = holder(EntryType.COLLECTIVE, false);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(statementRepository.findByHolderIdOrderByIssuedAtDesc(h.getId())).thenReturn(List.of());
        when(jurisdictionConfig.resolveRegisterDocumentProfile(any(), eq(false)))
                .thenReturn(new RegisterDocumentProfile("BESTANDSBESTAETIGUNG", "Bestandsbestätigung",
                        "Holding confirmation for a collectively held position", "nominee disclaimer", false));

        Optional<byte[]> result = newService().renderForDownload(h.getId());

        assertThat(result).isPresent();
        verify(statementRepository).save(any(RegisterStatement.class));
    }

    @Test
    @DisplayName("renderForDownload returns empty for an unknown holder, without touching the register")
    void renderForDownloadUnknownHolderReturnsEmpty() {
        UUID unknown = UUID.randomUUID();
        when(holderRepository.findById(unknown)).thenReturn(Optional.empty());

        assertThat(newService().renderForDownload(unknown)).isEmpty();
        verify(statementRepository, never()).save(any());
    }

    @Test
    @DisplayName("issueForHolder publishes RegisterStatementIssuedEvent")
    void issueForHolderPublishesAuditEvent() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);

        newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        ArgumentCaptor<RegisterStatementIssuedEvent> captor = ArgumentCaptor.forClass(RegisterStatementIssuedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().holderId()).isEqualTo(h.getId());
        assertThat(captor.getValue().assetId()).isEqualTo(h.getAssetId());
        assertThat(captor.getValue().trigger()).isEqualTo(StatementTrigger.ANNUAL);
    }

    @Test
    @DisplayName("renderForDownload publishes RegisterStatementIssuedEvent for a newly logged issuance")
    void renderForDownloadPublishesAuditEvent() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, false);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(statementRepository.findByHolderIdOrderByIssuedAtDesc(h.getId())).thenReturn(List.of());

        newService().renderForDownload(h.getId());

        ArgumentCaptor<RegisterStatementIssuedEvent> captor = ArgumentCaptor.forClass(RegisterStatementIssuedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().trigger()).isEqualTo(StatementTrigger.ON_DEMAND);
    }

    @Test
    @DisplayName("statement PDF is PAdES-signed when a signing keystore is configured")
    void issueForHolderSignsWhenConfigured() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(true);
        when(signingService.isConfigured()).thenReturn(true);
        when(signingService.signPdf(any(), anyString())).thenReturn("signed-bytes".getBytes());

        newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL);

        verify(signingService).signPdf(any(), anyString());
    }

    // ── 9A-05: no disclosure from an unreconciled register; entity-level blocks are disclosed ──

    private Asset blockAsset(AssetHolder h) {
        Asset asset = assetRepository.findById(h.getAssetId()).orElseThrow();
        asset.setHolderSyncStatus(de.makibytes.registerwerk.asset.api.HolderSyncStatus.BLOCKED);
        asset.setLastSuccessfulHolderSyncAt(Instant.parse("2026-09-01T10:15:00Z"));
        return asset;
    }

    @Test
    @DisplayName("issueForHolder is refused while the asset's holder sync is BLOCKED: nothing is saved or e-mailed")
    void issueForHolder_refusedWhileHolderSyncBlocked() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        blockAsset(h);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL))
                .isInstanceOf(de.makibytes.registerwerk.shared.RegisterNotReconciledException.class)
                .hasMessageContaining("2026-09-01 10:15 UTC");
        verify(statementRepository, never()).save(any());
        verify(emailPort, never()).sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString());
    }

    @Test
    @DisplayName("the self-service download is refused while BLOCKED and writes no ON_DEMAND row")
    void renderForDownload_refusedWhileBlocked() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        blockAsset(h);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> newService().renderForDownload(h.getId()))
                .isInstanceOf(de.makibytes.registerwerk.shared.RegisterNotReconciledException.class);
        verify(statementRepository, never()).save(any());
    }

    @Test
    @DisplayName("an entity-level Sperrvermerk (placed via another wallet) is disclosed: the digest covers it")
    void entityScopedBlockOnOtherWalletIsDisclosed() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true); // holder row on wallet W2
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString())).thenReturn(true);

        String baseline = newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow().getContentHash();

        de.makibytes.registerwerk.kyc.api.HolderBlock block = new de.makibytes.registerwerk.kyc.api.HolderBlock();
        block.setBlockType(de.makibytes.registerwerk.kyc.api.HolderBlock.BlockType.PFAENDUNG);
        block.setEntityId(h.getInvestorId());
        block.setWalletAddress("0xw1-another-wallet-of-the-same-entity");
        block.setLegalBasis("AG Bonn 12 C 34/26");
        when(blockRepository.findByEntityIdAndStatusIn(eq(h.getInvestorId()), any())).thenReturn(List.of(block));

        String withBlock = newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow().getContentHash();
        assertThat(withBlock).isNotEqualTo(baseline);
    }

    @Test
    @DisplayName("a block scoped to another asset is not disclosed here; a block found by wallet AND entity counts once")
    void blocksAreFilteredByAssetAndDeduplicated() {
        AssetHolder h = holder(EntryType.INDIVIDUAL, true);
        when(holderRepository.findById(h.getId())).thenReturn(Optional.of(h));
        wireSupportingData(h);
        when(emailPort.sendHtmlWithPdf(anyString(), anyString(), anyString(), any(), any(), anyString())).thenReturn(true);
        String baseline = newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow().getContentHash();

        de.makibytes.registerwerk.kyc.api.HolderBlock other = new de.makibytes.registerwerk.kyc.api.HolderBlock();
        other.setBlockType(de.makibytes.registerwerk.kyc.api.HolderBlock.BlockType.PFAENDUNG);
        other.setEntityId(h.getInvestorId());
        other.setAssetId(UUID.randomUUID()); // some OTHER asset
        when(blockRepository.findByEntityIdAndStatusIn(eq(h.getInvestorId()), any())).thenReturn(List.of(other));
        assertThat(newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow().getContentHash())
                .isEqualTo(baseline);

        de.makibytes.registerwerk.kyc.api.HolderBlock both = new de.makibytes.registerwerk.kyc.api.HolderBlock();
        both.setBlockType(de.makibytes.registerwerk.kyc.api.HolderBlock.BlockType.PFAENDUNG);
        both.setEntityId(h.getInvestorId());
        both.setLegalBasis("x");
        org.springframework.test.util.ReflectionTestUtils.setField(both, "id", UUID.randomUUID());
        when(blockRepository.findByWalletAddressAndStatusIn(eq(h.getWalletAddress()), any())).thenReturn(List.of(both));
        when(blockRepository.findByEntityIdAndStatusIn(eq(h.getInvestorId()), any())).thenReturn(List.of());
        String viaWallet = newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow().getContentHash();
        when(blockRepository.findByEntityIdAndStatusIn(eq(h.getInvestorId()), any())).thenReturn(List.of(both));
        assertThat(newService().issueForHolder(h.getId(), StatementTrigger.ANNUAL).orElseThrow().getContentHash()).isEqualTo(viaWallet);
    }
}
