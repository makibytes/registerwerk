package de.makibytes.registerwerk.registertransfer.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.TokenAdminPort;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.crypto.api.AlgorithmBrokenException;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.erc3643.api.Erc3643HolderWalletPort;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItemRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationRepository;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCase;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCaseRepository;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceWatch;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceWatchRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Register divergence monitor")
class RegisterDivergenceMonitorTest {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    private final RegisterDivergenceCaseRepository cases = mock(RegisterDivergenceCaseRepository.class);
    private final RegisterDivergenceWatchRepository watches = mock(RegisterDivergenceWatchRepository.class);
    private final HolderKeyMigrationRepository migrations = mock(HolderKeyMigrationRepository.class);
    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final AssetRepository assets = mock(AssetRepository.class);
    private final TokenTransferRepository transfers = mock(TokenTransferRepository.class);
    private final CryptoPolicy policy = mock(CryptoPolicy.class);
    private final TokenAdminPort tokens = mock(TokenAdminPort.class);
    private final Erc3643HolderWalletPort suites = mock(Erc3643HolderWalletPort.class);

    @BeforeEach
    void setUp() {
        when(policy.state(any())).thenReturn(AlgorithmState.ACCEPTED);
        when(watches.findById(any())).thenReturn(Optional.empty());
        when(watches.save(any())).thenAnswer(call -> call.getArgument(0));
        when(cases.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    }

    private RegisterDivergenceMonitor monitor(boolean autoPause) {
        return new RegisterDivergenceMonitor(cases, watches, migrations, mock(HolderKeyMigrationItemRepository.class),
                deployments, assets, transfers, mock(BlockchainTransactionService.class), policy, tokens, suites,
                mock(ApplicationEventPublisher.class), mock(PlatformTransactionManager.class),
                Clock.fixed(NOW, ZoneOffset.UTC), new SimpleMeterRegistry(), autoPause, Duration.ofDays(7));
    }

    /** A deployment with one foreign transfer on it, seen because {@code broken} is declared BROKEN. */
    private AssetDeployment foreignTransfer(AlgorithmId broken, Chain chain, TokenStandard standard) {
        when(policy.state(broken)).thenReturn(AlgorithmState.BROKEN);
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(UUID.randomUUID());
        deployment.setAssetId(UUID.randomUUID());
        deployment.setChain(chain);
        when(deployments.findAll()).thenReturn(List.of(deployment));
        Asset asset = new Asset();
        asset.setTokenStandard(standard);
        when(assets.findById(deployment.getAssetId())).thenReturn(Optional.of(asset));
        TokenTransfer transfer = new TokenTransfer();
        transfer.setFromAddress("0xholder");
        transfer.setToAddress("0xthief");
        transfer.setAmount(BigDecimal.TEN);
        transfer.setTxHash("0xfeed");
        transfer.setOccurredAt(NOW);
        TokenTransfer mint = new TokenTransfer();
        mint.setFromAddress("0x0000000000000000000000000000000000000000");
        when(transfers.findFinalizedMovementsSince(eq(deployment.getId()), any()))
                .thenReturn(List.of(mint, transfer));
        return deployment;
    }

    private RegisterDivergenceCase storedCase() {
        ArgumentCaptor<RegisterDivergenceCase> captor = ArgumentCaptor.forClass(RegisterDivergenceCase.class);
        verify(cases).save(captor.capture());
        return captor.getValue();
    }

    @ParameterizedTest(name = "{1} {2}")
    @CsvSource({
            "ECDSA_SECP256K1, ETHEREUM, ERC20,          Pause submitted",
            "ECDSA_SECP256K1, ETHEREUM, ERC3643,        Pause submitted",
            "ECDSA_SECP256K1, ETHEREUM, ERC4626,        No automatic pause",
            "ED25519,         SOLANA,   SPL,            No automatic pause",
            "STARK_ECDSA,     STARKNET, STARKNET_ERC20, No automatic pause",
    })
    @DisplayName("a broken scheme makes every movement on its chains suspect; only the plain tokens are paused")
    void brokenSchemeWatchesAndPauses(AlgorithmId algorithm, Chain chain, TokenStandard standard, String outcome) {
        foreignTransfer(algorithm, chain, standard);

        assertThat(monitor(true).scan()).isEqualTo(1);

        assertThat(storedCase().getDetectionReason())
                .isEqualTo(RegisterDivergenceCase.DetectionReason.BROKEN_SCHEME);
        assertThat(storedCase().getPauseOutcome()).startsWith(outcome);
        assertThat(storedCase().getLogIndex()).isEqualTo(-1);
    }

    @Test
    @DisplayName("the watch starts when the scheme is first seen broken, and is dropped when it is trusted again")
    void watchSince() {
        when(policy.state(AlgorithmId.ED25519)).thenReturn(AlgorithmState.BROKEN);
        RegisterDivergenceWatch old = new RegisterDivergenceWatch(AlgorithmId.ECDSA_SECP256K1.id(), NOW);
        when(watches.findById(AlgorithmId.ECDSA_SECP256K1.id())).thenReturn(Optional.of(old));

        monitor(true).scan();

        verify(watches).delete(old);
        ArgumentCaptor<RegisterDivergenceWatch> started = ArgumentCaptor.forClass(RegisterDivergenceWatch.class);
        verify(watches).save(started.capture());
        assertThat(started.getValue().getSince()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("nothing is scanned while every scheme is trusted and no migration is open")
    void quiet() {
        assertThat(monitor(true).scan()).isZero();
        verify(deployments, never()).findAll();
    }

    @Test
    @DisplayName("with automatic pause off, or with the algorithm not to be signed with, the case says what to do")
    void pauseNotSent() {
        foreignTransfer(AlgorithmId.ECDSA_SECP256K1, Chain.ETHEREUM, TokenStandard.ERC20);
        monitor(false).scan();
        assertThat(storedCase().getPauseOutcome()).contains("switched off");
        verify(tokens, never()).pause(any(), any(), any());
    }

    @Test
    @DisplayName("a refused signature is explained, any other failure is quoted and cut to the column")
    void pauseFails() {
        AssetDeployment deployment =
                foreignTransfer(AlgorithmId.ECDSA_SECP256K1, Chain.ETHEREUM, TokenStandard.ERC20);
        when(tokens.pause(eq(deployment.getId()), any(), any()))
                .thenThrow(new AlgorithmBrokenException(AlgorithmId.ECDSA_SECP256K1, "signing"))
                .thenThrow(new IllegalStateException("x".repeat(900)));
        RegisterDivergenceMonitor monitor = monitor(true);

        monitor.scan();
        ArgumentCaptor<RegisterDivergenceCase> captor = ArgumentCaptor.forClass(RegisterDivergenceCase.class);
        verify(cases).save(captor.capture());
        assertThat(captor.getValue().getPauseOutcome()).contains("break-glass");

        monitor.scan();
        verify(cases, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getValue().getPauseOutcome()).startsWith("Pause failed").hasSize(500);
    }

    @Test
    @DisplayName("a transfer another replica recorded first is not reported twice")
    void duplicate() {
        foreignTransfer(AlgorithmId.ECDSA_SECP256K1, Chain.ETHEREUM, TokenStandard.ERC20);
        when(cases.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("unique"));

        assertThat(monitor(true).scan()).isZero();

        verify(tokens, never()).pause(any(), any(), any());
    }

    @Test
    @DisplayName("a case is closed with a finding, once")
    void resolve() {
        RegisterDivergenceMonitor monitor = monitor(true);
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> monitor.resolve(id, " ", UUID.randomUUID(), "COMPLIANCE_OFFICER"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> monitor.resolve(id, "done", UUID.randomUUID(), "COMPLIANCE_OFFICER"))
                .isInstanceOf(de.makibytes.registerwerk.shared.EntityNotFoundException.class);
    }
}
