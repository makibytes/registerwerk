package de.makibytes.registerwerk.registertransfer.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.asset.api.OpenSubscriptionOrdersPort;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.internal.TokenAdminService;
import de.makibytes.registerwerk.blockchain.internal.tx.BlockchainTransaction;
import de.makibytes.registerwerk.blockchain.internal.tx.BlockchainTransactionRepository;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.customer.api.EntityStatus;
import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.KycStatus;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.erc3643.api.Erc3643HolderWalletPort;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.indexer.api.HolderDataService;
import de.makibytes.registerwerk.indexer.api.IndexingCoverage;
import de.makibytes.registerwerk.indexer.api.RegisterAsOfQuery;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.kyc.api.OutboundDestinationGate;
import de.makibytes.registerwerk.orgidentity.api.WalletSignatureVerifier;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItem;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCase;
import de.makibytes.registerwerk.screening.api.ScreeningGate;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The holder key migration against a real database (its tables, the wallet index, the holder sync): the chain calls are
 * mocked and the indexed transfers that would follow them are written as rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Holder key migration (integration)")
class HolderKeyMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.default-admin.email", () -> "admin@test.local");
        registry.add("registerwerk.auth.default-admin.password", () -> "Sup3rSecret!");
        // The test calls progress and scan itself.
        registry.add("registerwerk.register.divergence.interval", () -> "PT24H");
    }

    private static final String ZERO = "0x0000000000000000000000000000000000000000";
    private static final UUID FILER = UUID.randomUUID();
    private static final UUID VERIFIER = UUID.randomUUID();
    private static final UUID EXECUTOR = UUID.randomUUID();
    private static final UUID APPROVER = UUID.randomUUID();

    @MockitoBean ScreeningGate screeningGate;
    @MockitoBean TokenAdminService tokens;
    @MockitoBean Erc3643HolderWalletPort suites;
    @MockitoBean IndexingCoverage coverage;
    @MockitoBean WalletSignatureVerifier signatures;
    @MockitoBean HolderBlockGate holderBlocks;
    @MockitoBean OpenSubscriptionOrdersPort subscriptions;
    @Autowired BlockchainTransactionRepository transactionRows;
    @MockitoSpyBean OutboundDestinationGate destinations;

    @Autowired HolderKeyMigrationService service;
    @Autowired RegisterDivergenceMonitor divergences;
    @Autowired HolderDataService holderSync;
    @Autowired RegisterAsOfQuery asOf;
    @Autowired BlockchainTransactionService transactions;
    @Autowired AssetRepository assets;
    @Autowired AssetDeploymentRepository deployments;
    @Autowired AssetHolderRepository holders;
    @Autowired TokenTransferRepository transfers;
    @Autowired LegalEntityRepository entities;
    @Autowired ChainConfigRepository chainConfigs;

    @BeforeEach
    void chain() {
        when(coverage.evaluate(any())).thenReturn(IndexingCoverage.Coverage.ok());
        when(tokens.forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any()))
                .thenReturn(UUID.randomUUID());
        when(tokens.whitelist(any(), anyString(), any(), any())).thenReturn(UUID.randomUUID());
        when(tokens.freezeAddress(any(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(UUID.randomUUID());
        when(tokens.pause(any(), any(), any())).thenReturn(UUID.randomUUID());
    }

    @Test
    @DisplayName("ERC-20: freeze, forced transfer, and the register entry follows once the chain shows the units")
    void movesTheEntryOnceTheChainHasMoved() {
        Fixture f = fixture(TokenStandard.ERC20);

        HolderKeyMigration migration = request(f);
        assertThat(migration.getStatus()).isEqualTo(HolderKeyMigration.Status.REQUESTED);
        assertThatThrownBy(() -> service.verifyIdentity(migration.getId(),
                HolderKeyMigration.IdentityMethod.IN_PERSON, "file 1", FILER, "REGISTRY_ADMIN"))
                .isInstanceOf(InvalidStateTransitionException.class);
        service.freeze(migration.getId(), EXECUTOR, "REGISTRY_ADMIN");
        verify(tokens).freezeAddress(eq(f.deployment), eq(f.oldWallet), anyString(), anyString(), any(), any());
        // Not yet verified: nothing may move.
        assertThatThrownBy(() -> service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(InvalidStateTransitionException.class);
        service.verifyIdentity(migration.getId(), HolderKeyMigration.IdentityMethod.VIDEO_IDENTIFICATION,
                "call recording 7", VERIFIER, "COMPLIANCE_OFFICER");

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER); // a second click sends nothing

        verify(tokens).whitelist(eq(f.deployment), eq(f.newWallet), any(), any());
        verify(tokens, times(1)).forcedTransfer(eq(f.deployment), eq(f.oldWallet), eq(f.newWallet),
                eq(BigInteger.valueOf(100)), anyString(), any(), any());
        assertThat(item(migration).getStatus()).isEqualTo(HolderKeyMigrationItem.Status.SUBMITTED);
        AssetHolder successor = holders.findActiveByAssetIdAndWalletAddress(f.asset, f.newWallet).orElseThrow();
        assertThat(successor.getNominalAmount()).isEqualByComparingTo("0");
        assertThat(holders.findById(f.holder).orElseThrow().getWalletAddress()).isEqualTo(f.oldWallet);

        Instant beforeTransfer = Instant.now();
        transfer(f, f.oldWallet, f.newWallet, 100, hash());
        holderSync.syncHoldersFromBlockchain(f.asset);
        HolderKeyMigration done = service.progress(migration.getId());

        assertThat(done.getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
        AssetHolder entry = holders.findById(f.holder).orElseThrow();
        assertThat(entry.getWalletAddress()).isEqualTo(f.newWallet);
        assertThat(entry.getNominalAmount()).isEqualByComparingTo("100");
        assertThat(entry.getThirdPartyRights()).isEqualTo("Pledge in favour of Example Bank");
        assertThat(entry.getRemovedAt()).isNull();
        assertThat(holders.findById(successor.getId()).orElseThrow().getRemovedAt()).isNotNull();
        verify(tokens).unwhitelist(eq(f.deployment), eq(f.oldWallet), any(), any());
        assertThat(service.stillHeldBy(done)).isEmpty();
        // The holder sync stays clean, and a position from before the move belongs to the new wallet.
        holderSync.syncHoldersFromBlockchain(f.asset);
        assertThat(holders.findById(f.holder).orElseThrow().getNominalAmount()).isEqualByComparingTo("100");
        assertThat(asOf.balancesAsOf(f.asset, beforeTransfer).balances())
                .containsOnlyKeys(f.newWallet)
                .satisfies(balances -> assertThat(balances.get(f.newWallet)).isEqualByComparingTo("100"));
    }

    @Test
    @DisplayName("a position without a deployment moves in the register alone")
    void registerOnlyPosition() {
        Fixture f = fixture(null);
        HolderKeyMigration migration = verified(request(f));

        HolderKeyMigration done = service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);

        assertThat(done.getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
        AssetHolder entry = holders.findById(f.holder).orElseThrow();
        assertThat(entry.getWalletAddress()).isEqualTo(f.newWallet);
        assertThat(entry.getNominalAmount()).isEqualByComparingTo("100");
        verify(tokens, never()).forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("ERC-3643: the new wallet is registered first, the transfer goes with the next execution")
    void erc3643RegistersTheNewWalletFirst() {
        Fixture f = fixture(TokenStandard.ERC3643);
        when(suites.ensureRegistered(eq(f.deployment), eq(f.newWallet), any(), any(), any())).thenReturn(false, true);
        when(suites.forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any()))
                .thenReturn(UUID.randomUUID());
        HolderKeyMigration migration = verified(request(f));

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        assertThat(item(migration).getStatus()).isEqualTo(HolderKeyMigrationItem.Status.PREPARING);
        verify(suites, never()).forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any());

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        assertThat(item(migration).getStatus()).isEqualTo(HolderKeyMigrationItem.Status.SUBMITTED);
        verify(suites).forcedTransfer(eq(f.deployment), eq(f.oldWallet), eq(f.newWallet), any(), anyString(), any(),
                any());
    }

    @Test
    @DisplayName("units leaving the old wallet without the registry open a case and pause the token once")
    void foreignMovementOpensACase() {
        Fixture f = fixture(TokenStandard.ERC20);
        HolderKeyMigration migration = request(f);
        String attacker = wallet();
        String ours = hash();
        transactions.record(ours, "forcedTransfer", f.deployment, f.asset, "ETHEREUM", "TESTNET",
                "0x" + "cc".repeat(20), java.util.Map.of());
        transfer(f, f.oldWallet, attacker, 10, ours);
        divergences.scan();
        assertThat(casesOf(f)).isEmpty();

        transfer(f, f.oldWallet, attacker, 40, hash());
        divergences.scan();
        assertThat(casesOf(f)).hasSize(1);
        transfer(f, f.oldWallet, attacker, 50, hash());
        divergences.scan();
        divergences.scan();

        verify(tokens, times(1)).pause(eq(f.deployment), any(), any());
        var cases = casesOf(f);
        // Once the identity is checked, a move to the new wallet is wanted, however it was made.
        transfer(f, f.oldWallet, f.newWallet, 1, hash());
        divergences.scan();
        assertThat(casesOf(f)).hasSize(3);
        verified(migration);
        transfer(f, f.oldWallet, f.newWallet, 1, hash());
        divergences.scan();
        assertThat(casesOf(f)).hasSize(3);
        assertThat(cases).hasSize(2).allSatisfy(c -> {
            assertThat(c.getDetectionReason()).isEqualTo(RegisterDivergenceCase.DetectionReason.MIGRATING_WALLET);
            assertThat(c.getMigrationId()).isEqualTo(migration.getId());
        });
        assertThat(cases).anySatisfy(c -> assertThat(c.getPauseOutcome()).startsWith("Pause submitted"));

        var resolved = divergences.resolve(cases.get(0).getId(), "Reported to the police", VERIFIER, "COMPLIANCE_OFFICER");
        assertThat(resolved.getStatus()).isEqualTo(RegisterDivergenceCase.Status.RESOLVED);
        assertThatThrownBy(() -> divergences.resolve(cases.get(0).getId(), "again", VERIFIER, "COMPLIANCE_OFFICER"))
                .isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    @DisplayName("refused: another holder's wallet, a second open request, and a withdrawal after units moved")
    void refusals() {
        Fixture f = fixture(TokenStandard.ERC20);
        Fixture other = fixture(TokenStandard.ERC20);
        assertThatThrownBy(() -> service.request(new HolderKeyMigrationService.Request(f.investor, f.oldWallet,
                other.oldWallet, "lost key", null), false, FILER, "REGISTRY_ADMIN"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("another holder");
        assertThatThrownBy(() -> service.request(new HolderKeyMigrationService.Request(f.investor, other.oldWallet,
                wallet(), "lost key", null), false, FILER, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);

        HolderKeyMigration migration = verified(request(f));
        assertThatThrownBy(() -> request(f)).isInstanceOf(InvalidStateTransitionException.class);
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        assertThatThrownBy(() -> service.close(migration.getId(), "changed my mind", false, null, EXECUTOR,
                "REGISTRY_ADMIN"))
                .isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    @DisplayName("a request that has moved nothing can be withdrawn by its holder, and by nobody else's")
    void withdrawal() {
        Fixture f = fixture(TokenStandard.ERC20);
        HolderKeyMigration migration = request(f);
        assertThatThrownBy(() -> service.close(migration.getId(), "mistake", true, UUID.randomUUID(), FILER,
                "INVESTOR")).isInstanceOf(de.makibytes.registerwerk.shared.EntityNotFoundException.class);

        HolderKeyMigration closed = service.close(migration.getId(), "mistake", true, f.investor, FILER, "INVESTOR");

        assertThat(closed.getStatus()).isEqualTo(HolderKeyMigration.Status.CANCELLED);
        assertThat(request(f).getStatus()).isEqualTo(HolderKeyMigration.Status.REQUESTED);
    }

    @Test
    @DisplayName("a holder proves control of the new wallet by signing with it")
    void holderSignsWithTheNewWallet() {
        Fixture f = fixture(TokenStandard.ERC20);
        var unsigned = new HolderKeyMigrationService.Request(f.investor, f.oldWallet, f.newWallet, "lost", " ");
        assertThatThrownBy(() -> service.request(unsigned, true, FILER, "INVESTOR"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Sign the message");
        var signed = new HolderKeyMigrationService.Request(f.investor, f.oldWallet, f.newWallet, "lost", "0xabc");
        doThrow(new IllegalArgumentException("not this wallet")).doNothing()
                .when(signatures).verifyPersonalSign(any(), anyString(), anyString(), anyString());
        assertThatThrownBy(() -> service.request(signed, true, FILER, "INVESTOR"))
                .hasMessageContaining("not this wallet");

        HolderKeyMigration migration = service.request(signed, true, FILER, "INVESTOR");

        assertThat(migration.getNewWalletProof()).isEqualTo(HolderKeyMigration.NewWalletProof.SIGNATURE);
        verify(signatures, times(2)).verifyPersonalSign(eq(f.chainConfig),
                eq(HolderKeyMigrationService.signingMessage(f.investor, f.oldWallet, f.newWallet)), eq("0xabc"),
                eq(f.newWallet));
        assertThat(service.listForHolder(f.investor)).extracting(HolderKeyMigration::getId)
                .containsExactly(migration.getId());
        assertThat(service.list()).extracting(HolderKeyMigration::getId).contains(migration.getId());
    }

    @Test
    @DisplayName("refused: Sperrvermerk, another kind of address, no reason, a target already in the asset, open orders")
    void requestGuards() {
        Fixture f = fixture(TokenStandard.ERC20);
        assertRefused(f, f.oldWallet, f.oldWallet, "r", "differ");
        assertRefused(f, f.oldWallet, "0x" + "a".repeat(64), "r", "same kind");
        assertRefused(f, f.oldWallet, " ", "r", "Both wallet addresses");
        assertRefused(f, f.oldWallet, f.newWallet, " ", "reason is required");

        AssetHolder second = new AssetHolder();
        second.setAssetId(f.asset);
        second.setInvestorId(f.investor);
        second.setWalletAddress(wallet());
        String taken = holders.saveAndFlush(second).getWalletAddress();
        assertRefused(f, f.oldWallet, taken, "r", "already has a register entry");

        when(subscriptions.openOrders(f.asset)).thenReturn(List.of(new OpenSubscriptionOrdersPort.OpenOrder(
                UUID.randomUUID(), f.investor, f.oldWallet, BigDecimal.ONE, null, "SUBMITTED")));
        assertRefused(f, f.oldWallet, f.newWallet, "r", "subscription order");
        when(subscriptions.openOrders(f.asset)).thenReturn(List.of());

        when(holderBlocks.isBlocked(f.investor, f.newWallet)).thenReturn(true);
        assertRefused(f, f.oldWallet, f.newWallet, "r", "§16");
    }

    @Test
    @DisplayName("no automatic forced transfer: the operator's transfer is recorded once it is indexed")
    void manualTransferIsRecorded() {
        Fixture f = fixture(TokenStandard.ERC721);
        HolderKeyMigration migration = verified(request(f));
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        HolderKeyMigrationItem item = item(migration);
        assertThat(item.getMode()).isEqualTo(HolderKeyMigrationItem.Mode.MANUAL);
        assertThat(item.getStatus()).isEqualTo(HolderKeyMigrationItem.Status.PENDING);
        verify(tokens, never()).forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any());
        String moved = hash();
        assertThatThrownBy(() -> service.recordTransfer(migration.getId(), item.getId(), moved, "trust me", EXECUTOR,
                "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("indexed");

        transfer(f, f.oldWallet, f.newWallet, 100, moved);
        HolderKeyMigration done = service.recordTransfer(migration.getId(), item.getId(), moved, null, EXECUTOR,
                "REGISTRY_ADMIN", APPROVER);

        assertThat(done.getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
        assertThat(holders.findById(f.holder).orElseThrow().getWalletAddress()).isEqualTo(f.newWallet);
    }

    @Test
    @DisplayName("an unsent or failed forced transfer is sent again on the next execution")
    void failedTransferIsSentAgain() {
        Fixture f = fixture(TokenStandard.ERC20);
        HolderKeyMigration migration = verified(request(f));
        UUID failed = transactions.record(hash(), "forcedTransfer", f.deployment, f.asset, "ETHEREUM", "TESTNET",
                "0x" + "cc".repeat(20), java.util.Map.of());
        when(tokens.forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any()))
                .thenThrow(new IllegalStateException("node unreachable")).thenReturn(failed);

        when(coverage.evaluate(any())).thenReturn(IndexingCoverage.Coverage.notIndexed("lagging"));
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        assertThat(item(migration).getNote()).contains("not indexed");
        when(coverage.evaluate(any())).thenReturn(IndexingCoverage.Coverage.ok());

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        assertThat(item(migration).getStatus()).isEqualTo(HolderKeyMigrationItem.Status.PENDING);
        assertThat(item(migration).getNote()).contains("node unreachable");

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        var row = transactionRows.findById(failed).orElseThrow();
        row.setStatus(BlockchainTransaction.Status.FAILED);
        transactionRows.saveAndFlush(row);
        service.progressAll();
        assertThat(item(migration).getNote()).contains("failed on chain");

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        verify(tokens, times(3)).forcedTransfer(eq(f.deployment), anyString(), anyString(), any(), anyString(), any(),
                any());
    }

    @Test
    @DisplayName("ERC-3643: the old wallet is frozen in the suite and taken out of its identity registry afterwards")
    void erc3643CleansUpTheOldWallet() {
        Fixture f = fixture(TokenStandard.ERC3643);
        when(suites.ensureRegistered(any(), anyString(), any(), any(), any())).thenReturn(true);
        when(suites.freeze(any(), anyString(), any(), any())).thenReturn(UUID.randomUUID());
        when(suites.forcedTransfer(any(), anyString(), anyString(), any(), anyString(), any(), any()))
                .thenReturn(UUID.randomUUID());
        HolderKeyMigration migration = verified(request(f));
        service.freeze(migration.getId(), EXECUTOR, "REGISTRY_ADMIN");
        assertThat(item(migration).getFreezeTxId()).isNotNull();
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        transfer(f, f.oldWallet, f.newWallet, 100, hash());

        assertThat(service.progress(migration.getId()).getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
        verify(suites).deregister(eq(f.deployment), eq(f.oldWallet), any(), any());
        assertThat(service.progress(migration.getId()).getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
    }

    @Test
    @DisplayName("chain refusals are kept on the position instead of failing the whole migration")
    void chainRefusalsAreNoted() {
        Fixture f = fixture(TokenStandard.ERC20);
        HolderKeyMigration migration = verified(request(f));
        when(tokens.freezeAddress(any(), anyString(), anyString(), anyString(), any(), any()))
                .thenThrow(new IllegalStateException("no freeze"));
        service.freeze(migration.getId(), EXECUTOR, "REGISTRY_ADMIN");
        assertThat(item(migration).getNote()).contains("Not frozen: no freeze");

        when(tokens.whitelist(any(), anyString(), any(), any())).thenThrow(new IllegalStateException("no whitelist"));
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        assertThat(item(migration).getNote()).contains("Transfer not sent: no whitelist");
        assertThat(item(migration).getStatus()).isEqualTo(HolderKeyMigrationItem.Status.PENDING);

        // Nothing has moved, so it can still be refused; the temporary entry for the new wallet goes with it.
        assertThat(service.close(migration.getId(), "chain refuses", false, null, EXECUTOR, "REGISTRY_ADMIN")
                .getStatus()).isEqualTo(HolderKeyMigration.Status.REJECTED);
        assertThat(holders.findActiveByAssetIdAndWalletAddress(f.asset, f.newWallet)).isEmpty();
        assertThatThrownBy(() -> service.close(migration.getId(), " ", false, null, EXECUTOR, "REGISTRY_ADMIN"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("nothing on chain yet: the register's own amount moves with the entry and is not overwritten")
    void unmintedEntryKeepsItsAmount() {
        Fixture f = fixture(TokenStandard.ERC20, Chain.ETHEREUM, wallet(), wallet(), false);
        HolderKeyMigration migration = verified(request(f));

        HolderKeyMigration done = service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);

        assertThat(done.getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
        AssetHolder entry = holders.findById(f.holder).orElseThrow();
        assertThat(entry.getWalletAddress()).isEqualTo(f.newWallet);
        assertThat(entry.getNominalAmount()).isEqualByComparingTo("100");
        assertThat(entry.isChainDerived()).isFalse();
        verify(tokens, never()).forcedTransfer(eq(f.deployment), anyString(), anyString(), any(), anyString(), any(),
                any());
    }

    @Test
    @DisplayName("a new wallet the destination gate refuses gets no entry and nothing is sent")
    void refusedDestination() {
        Fixture f = fixture(TokenStandard.ERC20);
        HolderKeyMigration migration = verified(request(f));
        doThrow(new IllegalStateException("not eligible")).when(destinations)
                .require(f.asset, f.newWallet, "holder key migration");

        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);

        assertThat(item(migration).getNote()).contains("New wallet refused: not eligible");
        assertThat(item(migration).getSuccessorHolderId()).isNull();
        assertThat(holders.findActiveByAssetIdAndWalletAddress(f.asset, f.newWallet)).isEmpty();
        verify(tokens, never()).forcedTransfer(eq(f.deployment), anyString(), anyString(), any(), anyString(), any(),
                any());
    }

    @Test
    @DisplayName("an unindexed chain: the operator's statement stands in for the indexed transfer")
    void unindexedChainTakesAStatement() {
        String old = "4Nd1mBQtrMJVYVfKf2PJy9NZUZdTAsp7D4xWLs4gDB4T";
        String next = "9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM";
        Fixture f = fixture(TokenStandard.SPL, Chain.SOLANA, old, next);
        HolderKeyMigration migration = verified(request(f));
        service.execute(migration.getId(), EXECUTOR, "REGISTRY_ADMIN", APPROVER);
        UUID item = item(migration).getId();
        assertThatThrownBy(() -> service.recordTransfer(migration.getId(), item, null, " ", EXECUTOR,
                "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("state how");

        HolderKeyMigration done = service.recordTransfer(migration.getId(), item, null,
                "Checked in the explorer, slot 1", EXECUTOR, "REGISTRY_ADMIN", APPROVER);

        assertThat(done.getStatus()).isEqualTo(HolderKeyMigration.Status.COMPLETED);
        AssetHolder entry = holders.findById(f.holder).orElseThrow();
        assertThat(entry.getWalletAddress()).isEqualTo(next);
        // The chain cannot be observed, so the register's figure stands.
        assertThat(entry.getNominalAmount()).isEqualByComparingTo("100");
    }

    private void assertRefused(Fixture f, String old, String next, String reason, String message) {
        assertThatThrownBy(() -> service.request(
                new HolderKeyMigrationService.Request(f.investor, old, next, reason, null), false, FILER,
                "REGISTRY_ADMIN"))
                .isInstanceOf(RuntimeException.class).hasMessageContaining(message);
    }

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private record Fixture(UUID investor, UUID asset, UUID deployment, UUID holder, UUID chainConfig,
                           String oldWallet, String newWallet) {}

    private HolderKeyMigration request(Fixture f) {
        return service.request(new HolderKeyMigrationService.Request(f.investor, f.oldWallet, f.newWallet,
                "ECDSA key in doubt", null), false, FILER, "REGISTRY_ADMIN");
    }

    private HolderKeyMigration verified(HolderKeyMigration migration) {
        return service.verifyIdentity(migration.getId(), HolderKeyMigration.IdentityMethod.IN_PERSON, "file 1",
                VERIFIER, "COMPLIANCE_OFFICER");
    }

    private List<RegisterDivergenceCase> casesOf(Fixture f) {
        return divergences.list().stream().filter(c -> c.getDeploymentId().equals(f.deployment)).toList();
    }

    private HolderKeyMigrationItem item(HolderKeyMigration migration) {
        return service.itemsOf(migration.getId()).getFirst();
    }

    /** A holder with 100 units at an old wallet; {@code standard} null = the asset has no deployment. */
    private Fixture fixture(TokenStandard standard) {
        return fixture(standard, Chain.ETHEREUM, wallet(), wallet());
    }

    private Fixture fixture(TokenStandard standard, Chain chain, String old, String next) {
        return fixture(standard, chain, old, next, standard != null);
    }

    /** @param minted whether the units are on chain; if not, the entry is maintained in the register alone */
    private Fixture fixture(TokenStandard standard, Chain chain, String old, String next, boolean minted) {
        LegalEntity investor = entity();
        Asset asset = new Asset();
        asset.setAssetNumber("AST-" + UUID.randomUUID().toString().substring(0, 8));
        asset.setIssuerId(entity().getId());
        asset.setName("Key migration IT");
        asset.setTokenStandard(standard == null ? TokenStandard.ERC20 : standard);
        asset.setStatus(AssetStatus.ISSUED);
        asset.setCurrency("EUR");
        asset.setDenomination(BigDecimal.ONE);
        UUID assetId = assets.saveAndFlush(asset).getId();
        UUID deploymentId = null;
        if (standard != null) {
            AssetDeployment deployment = new AssetDeployment();
            deployment.setAssetId(assetId);
            deployment.setChain(chain);
            deployment.setNetwork(Network.TESTNET);
            deployment.setContractAddress(wallet());
            deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
            deployment.setChainConfigId(chainConfig());
            deploymentId = deployments.saveAndFlush(deployment).getId();
        }
        AssetHolder holder = new AssetHolder();
        holder.setAssetId(assetId);
        holder.setInvestorId(investor.getId());
        holder.setWalletAddress(old);
        holder.setNominalAmount(new BigDecimal("100"));
        holder.setChainDerived(minted);
        holder.setThirdPartyRights("Pledge in favour of Example Bank");
        Fixture fixture = new Fixture(investor.getId(), assetId, deploymentId, holders.saveAndFlush(holder).getId(),
                standard == null ? null : chainConfig(), old, next);
        if (deploymentId != null && minted) {
            transfer(fixture, ZERO, old, 100, hash());
        }
        return fixture;
    }

    private void transfer(Fixture f, String from, String to, long amount, String txHash) {
        TokenTransfer transfer = new TokenTransfer();
        transfer.setAssetId(f.asset);
        transfer.setDeploymentId(f.deployment);
        transfer.setChainConfigId(f.chainConfig);
        transfer.setContractAddress("0x" + "cc".repeat(20));
        transfer.setFromAddress(from);
        transfer.setToAddress(to);
        transfer.setAmount(BigDecimal.valueOf(amount));
        transfer.setEventType(ZERO.equals(from) ? TokenTransfer.EventType.MINT : TokenTransfer.EventType.TRANSFER);
        transfer.setTxHash(txHash);
        transfer.setLogIndex(0);
        transfer.setOccurredAt(Instant.now());
        transfer.setFinalityStatus(FinalityLevel.FINALIZED);
        transfers.saveAndFlush(transfer);
    }

    private UUID chainConfig() {
        return chainConfigs.findByIdentifier("KEY_MIGRATION_IT").orElseGet(() -> {
            ChainConfig chain = new ChainConfig();
            chain.setIdentifier("KEY_MIGRATION_IT");
            chain.setDisplayName("Key migration IT");
            chain.setChainType(ChainConfig.ChainType.EVM);
            chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
            chain.setRpcUrl("http://localhost:1");
            chain.setEnabled(false);
            return chainConfigs.saveAndFlush(chain);
        }).getId();
    }

    private LegalEntity entity() {
        LegalEntity entity = new LegalEntity();
        entity.setEntityNumber("KM-" + UUID.randomUUID().toString().substring(0, 8));
        entity.setType(EntityType.INVESTOR);
        entity.setStatus(EntityStatus.ACTIVE);
        entity.setCurrentName("Key migration test");
        entity.setKycStatus(KycStatus.APPROVED);
        return entities.saveAndFlush(entity);
    }

    private static String wallet() {
        byte[] bytes = new byte[20];
        ThreadLocalRandom.current().nextBytes(bytes);
        return "0x" + java.util.HexFormat.of().formatHex(bytes);
    }

    private static String hash() {
        byte[] bytes = new byte[32];
        ThreadLocalRandom.current().nextBytes(bytes);
        return "0x" + java.util.HexFormat.of().formatHex(bytes);
    }
}
