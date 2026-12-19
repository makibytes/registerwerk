package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.DurableEvmTransactionGateway;
import de.makibytes.registerwerk.blockchain.api.EvmContractService;
import de.makibytes.registerwerk.blockchain.api.ZamaRelayerClient;
import de.makibytes.registerwerk.blockchain.internal.deploy.SorobanTokenAdminService;
import de.makibytes.registerwerk.blockchain.internal.deploy.StarknetErc20AdminService;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.kyc.api.OutboundDestinationGate;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigInteger;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The Cairo ERC-20 (Starknet) and the Soroban RWA token (Stellar) take the same register operations as the EVM
 * tokens, through their own signing paths. The register gates run first; the transaction is recorded for the poller.
 */
@DisplayName("TokenAdminService on Starknet and Stellar")
class TokenAdminNativeTokensTest {

    private static final String HOLDER = "0x49d36570d4e46f48e99674bd3fcc84644ddd6b96f7c741b1562b82f9e004dc7";
    private static final UUID ACTOR = UUID.randomUUID();

    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final AssetLookupPort assets = mock(AssetLookupPort.class);
    private final DurableEvmTransactionGateway evmTransactions = mock(DurableEvmTransactionGateway.class);
    private final BlockchainTransactionService txService = mock(BlockchainTransactionService.class);
    private final HolderBlockGate holderBlockGate = mock(HolderBlockGate.class);
    private final OutboundDestinationGate destinationGate = mock(OutboundDestinationGate.class);
    private final TravelRuleGate travelRuleGate = mock(TravelRuleGate.class);
    private final StarknetErc20AdminService starknet = mock(StarknetErc20AdminService.class);
    private final SorobanTokenAdminService soroban = mock(SorobanTokenAdminService.class);
    private TokenAdminService service;

    @BeforeEach
    void setUp() {
        service = new TokenAdminService(deployments, assets, mock(EvmContractService.class), evmTransactions,
                txService, travelRuleGate, holderBlockGate, destinationGate, mock(ApplicationEventPublisher.class),
                mock(ZamaRelayerClient.class), mock(SolanaTokenAdminService.class),
                new NativeTokenAdmin(starknet, soroban));
        when(txService.record(anyString(), anyString(), any(), any(), anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(UUID.randomUUID());
    }

    private AssetDeployment deployment(Chain chain, TokenStandard standard) {
        AssetDeployment dep = new AssetDeployment();
        dep.setId(UUID.randomUUID());
        dep.setAssetId(UUID.randomUUID());
        dep.setChain(chain);
        dep.setNetwork(Network.TESTNET);
        dep.setContractAddress(chain == Chain.STELLAR ? "C" + "A".repeat(55) : "0x04a2be89cf7db5e2d698da900bd6e3dec83b7cf1");
        dep.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        when(deployments.findById(dep.getId())).thenReturn(Optional.of(dep));
        when(assets.findById(dep.getAssetId())).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(
                dep.getAssetId(), "Native bond", null, standard, null, null, UUID.randomUUID(), "N-1", "ISSUED")));
        return dep;
    }

    @Test
    @DisplayName("a Sperrvermerk freeze on Starknet is a freeze_address invoke, recorded for the poller, never an EVM call")
    void freezeOnStarknet() {
        AssetDeployment dep = deployment(Chain.STARKNET, TokenStandard.STARKNET_ERC20);
        when(starknet.freezeAddress(dep.getId(), HOLDER, "court order"))
                .thenReturn(CompletableFuture.completedFuture("0xstarktx"));

        UUID id = service.freezeAddress(dep.getId(), HOLDER, "court order", "§16 eWpG", ACTOR, "SYSTEM");

        assertThat(id).isNotNull();
        verify(txService).record(eq("0xstarktx"), eq("freezeAddress"), eq(dep.getId()), eq(dep.getAssetId()),
                eq("STARKNET"), eq("TESTNET"), eq(dep.getContractAddress()), anyMap());
        verifyNoInteractions(evmTransactions);
    }

    @Test
    @DisplayName("lifting the freeze on Stellar calls set_address_frozen(false)")
    void unfreezeOnStellar() {
        AssetDeployment dep = deployment(Chain.STELLAR, TokenStandard.SOROBAN_RWA);
        when(soroban.setAddressFrozen(dep.getId(), HOLDER, false))
                .thenReturn(CompletableFuture.completedFuture("stellartx"));

        service.unfreezeAfterBlockLift(dep.getId(), HOLDER);

        verify(soroban).setAddressFrozen(dep.getId(), HOLDER, false);
        verify(txService).record(eq("stellartx"), eq("unfreezeAddress"), eq(dep.getId()), eq(dep.getAssetId()),
                eq("STELLAR"), eq("TESTNET"), eq(dep.getContractAddress()), anyMap());
        verifyNoInteractions(evmTransactions);
    }

    @Test
    @DisplayName("a subscription mint on Starknet whitelists, waits for the sequencer, then mints; both are recorded")
    void subscriptionMintOnStarknet() {
        AssetDeployment dep = deployment(Chain.STARKNET, TokenStandard.STARKNET_ERC20);
        when(starknet.whitelist(dep.getId(), HOLDER)).thenReturn(CompletableFuture.completedFuture("0xwl"));
        when(starknet.mint(dep.getId(), HOLDER, BigInteger.TEN)).thenReturn(CompletableFuture.completedFuture("0xmint"));

        service.mintToSubscriber(dep.getId(), HOLDER, BigInteger.TEN, ACTOR, "REGISTRY_ADMIN");

        InOrder order = inOrder(destinationGate, starknet, txService);
        order.verify(destinationGate).require(dep.getAssetId(), HOLDER, "mint");
        order.verify(starknet).whitelist(dep.getId(), HOLDER);
        order.verify(starknet).awaitAccepted(dep.getId(), "0xwl");
        order.verify(starknet).mint(dep.getId(), HOLDER, BigInteger.TEN);
        verify(txService).record(eq("0xwl"), eq("whitelist"), any(), any(), anyString(), anyString(), anyString(), anyMap());
        verify(txService).record(eq("0xmint"), eq("mint"), any(), any(), anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    @DisplayName("a mint to a holder the register blocks is refused before anything is sent")
    void blockedHolderIsNotMinted() {
        AssetDeployment dep = deployment(Chain.STELLAR, TokenStandard.SOROBAN_RWA);
        when(holderBlockGate.isBlocked(any(), eq(HOLDER))).thenReturn(true);

        assertThatThrownBy(() -> service.mint(dep.getId(), HOLDER, BigInteger.ONE, ACTOR, "REGISTRY_ADMIN"))
                .isInstanceOf(de.makibytes.registerwerk.shared.ComplianceGateException.class);
        verify(soroban, never()).mint(any(), anyString(), any());
    }

    @Test
    @DisplayName("whitelist, unwhitelist and forced transfer reach the native service")
    void whitelistAndForcedTransfer() {
        AssetDeployment dep = deployment(Chain.STELLAR, TokenStandard.SOROBAN_RWA);
        when(soroban.whitelist(dep.getId(), HOLDER)).thenReturn(CompletableFuture.completedFuture("a"));
        when(soroban.removeFromWhitelist(dep.getId(), HOLDER)).thenReturn(CompletableFuture.completedFuture("b"));
        when(soroban.forcedTransfer(dep.getId(), HOLDER, "GDEST", BigInteger.TWO))
                .thenReturn(CompletableFuture.completedFuture("c"));

        service.whitelist(dep.getId(), HOLDER, ACTOR, "REGISTRY_ADMIN");
        service.unwhitelist(dep.getId(), HOLDER, ACTOR, "REGISTRY_ADMIN");
        service.forcedTransfer(dep.getId(), HOLDER, "GDEST", BigInteger.TWO, "BaFin order 4711", ACTOR, "REGISTRY_ADMIN");

        verify(destinationGate).require(dep.getAssetId(), HOLDER, "whitelist");
        verify(destinationGate).require(dep.getAssetId(), "GDEST", "forcedTransfer");
        verify(soroban).forcedTransfer(dep.getId(), HOLDER, "GDEST", BigInteger.TWO);
        verifyNoInteractions(evmTransactions);
    }

    @Test
    @DisplayName("an operation the native token does not offer is refused, not sent as an EVM call")
    void unsupportedOperationIsRefused() {
        AssetDeployment dep = deployment(Chain.STARKNET, TokenStandard.STARKNET_ERC20);

        assertThatThrownBy(() -> service.pause(dep.getId(), ACTOR, "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("STARKNET");
        verifyNoInteractions(evmTransactions);
    }
}
