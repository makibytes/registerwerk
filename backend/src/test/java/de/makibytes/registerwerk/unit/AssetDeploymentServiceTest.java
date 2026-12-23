package de.makibytes.registerwerk.unit;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.asset.internal.AssetDeploymentService;
import de.makibytes.registerwerk.asset.internal.AssetDeploymentCompletionWriter;
import org.springframework.context.ApplicationEventPublisher;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.BlockchainTxProperties;
import de.makibytes.registerwerk.blockchain.api.EvmContractService;
import de.makibytes.registerwerk.blockchain.api.EvmFinalityResolver;
import de.makibytes.registerwerk.blockchain.api.TokenDeploymentPort;
import de.makibytes.registerwerk.blockchain.api.TokenDeploymentResult;
import de.makibytes.registerwerk.asset.events.DeploymentConfirmedEvent;
import de.makibytes.registerwerk.asset.events.DeploymentFailedEvent;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.erc3643.api.Erc3643DeploymentPort;
import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
@DisplayName("AssetDeploymentService unit tests")
class AssetDeploymentServiceTest {

    private static final String STARKNET_RPC_URL = "http://localhost/starknet-rpc";

    @Mock
    private AssetDeploymentRepository assetDeploymentRepository;

    @Mock
    private AssetRepository assetRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private TokenDeploymentPort tokenDeploymentPort;

    @Mock
    private Erc3643DeploymentPort erc3643DeploymentPort;

    @Mock
    private BlockchainClientRegistry blockchainClientRegistry;

    @Mock
    private EvmContractService evmContractService;

    @Mock
    private AssetDeploymentCompletionWriter completionWriter;

    @Mock
    private ChainConfigRepository chainConfigRepository;

    @Mock
    private de.makibytes.registerwerk.finality.api.ChainEffectRecorder chainEffectRecorder;

    @Mock
    private WalletSigner walletSigner;

    @Mock
    private de.makibytes.registerwerk.blockchain.api.SolanaFinalityReader solanaFinalityReader;

    @Mock
    private de.makibytes.registerwerk.blockchain.api.Erc7540AdminPort vaultAdminPort;

    @Mock
    private de.makibytes.registerwerk.deployment.api.AssetVaultStateRepository vaultStateRepository;

    /** Real instance (not a mock), same pattern as BlockchainTransactionServiceTest — a plain
     *  POJO with getters/setters is more reliable to configure directly than to stub. */
    private BlockchainTxProperties txProperties;

    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private MockRestServiceServer mockServer;

    /** Constructed manually in {@link #setUp} (not {@code @InjectMocks}) since two constructor
     *  params ({@code txProperties}, {@code restClientBuilder}) are deliberately real instances,
     *  not mocks — {@code @InjectMocks}' reflective auto-construction would otherwise still run
     *  during Mockito's annotation processing (before this class's own {@code @BeforeEach}) and
     *  NPE on {@code restClientBuilder.build()} exactly as it did before this fix, since no
     *  {@code @Mock RestClient.Builder} exists for it to find. */
    private AssetDeploymentService assetDeploymentService;

    @BeforeEach
    void setUp() {
        txProperties = new BlockchainTxProperties();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        EvmFinalityResolver finalityResolver = new EvmFinalityResolver(chainConfigRepository, txProperties);
        lenient().when(chainConfigRepository.findByIdentifierStartingWith(any()))
                .thenAnswer(invocation -> {
                    String prefix = invocation.getArgument(0);
                    ChainConfig config = new ChainConfig();
                    config.setId(UUID.randomUUID());
                    config.setIdentifier(prefix + "SEPOLIA");
                    config.setChainType(prefix.startsWith("SOLANA_")
                            ? ChainConfig.ChainType.SOLANA : ChainConfig.ChainType.EVM);
                    config.setNetworkType(ChainConfig.NetworkType.TESTNET);
                    config.setEnabled(true);
                    // Only meaningful for EVM chains; the non-EVM tests prove the gate ignores them.
                    config.setSupportsAmsterdam(config.getChainType() == ChainConfig.ChainType.EVM);
                    return List.of(config);
                });
        lenient().when(walletSigner.chainAddressForWallet(any(), any())).thenReturn("configured-owner");
        assetDeploymentService = new AssetDeploymentService(
                assetDeploymentRepository, assetRepository, eventPublisher, tokenDeploymentPort,
                erc3643DeploymentPort, blockchainClientRegistry, evmContractService, completionWriter,
                txProperties, chainConfigRepository, finalityResolver, restClientBuilder,
                chainEffectRecorder, walletSigner, solanaFinalityReader, vaultAdminPort,
                vaultStateRepository, false);
    }

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("deploy persists canonical chain identity and waits for commit before chain submission")
    void deploy_persistsChainIdentityAndSubmitsOnlyAfterCommit() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any())).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(deploymentId);
            return deployment;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.ERC20),
                eq(Chain.ETHEREUM), eq(Network.TESTNET), eq("configured-owner")))
                .thenReturn(CompletableFuture.completedFuture(TokenDeploymentResult.txOnly("0xtx")));
        TransactionSynchronizationManager.initSynchronization();

        AssetDeployment deployment = assetDeploymentService.deploy(
                assetId, Chain.ETHEREUM, Network.TESTNET, UUID.randomUUID());

        assertThat(deployment.getChainConfigId()).isNotNull();
        verify(walletSigner).chainAddressForWallet(deployment.getChainConfigId(), WalletRole.TOKEN_ADMIN);
        verify(tokenDeploymentPort, never()).deploy(any(), any(), any(), any(), any());

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());

        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.ERC20),
                eq(Chain.ETHEREUM), eq(Network.TESTNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("C5: the PENDING deployment row records the decimals the token is deployed with (0 for register tokens, the contract's fixed value otherwise)")
    void deploy_recordsDeployedDecimalsOnTheRow() {
        for (Object[] c : new Object[][] {
                {TokenStandard.ERC20, 0}, {TokenStandard.ERC3525, 0},
                {TokenStandard.STARKNET_ERC20, 0}, {TokenStandard.ERC4626, null}}) {
            TokenStandard standard = (TokenStandard) c[0];
            Integer expected = (Integer) c[1];
            UUID assetId = UUID.randomUUID();
            Asset asset = new Asset();
            asset.setId(assetId);
            asset.setTokenStandard(standard);
            when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
            when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
                AssetDeployment deployment = invocation.getArgument(0);
                deployment.setId(UUID.randomUUID());
                return deployment;
            });
            lenient().when(tokenDeploymentPort.deploy(any(), any(), any(), any(), any()))
                    .thenReturn(new CompletableFuture<>());
            Chain chain = standard == TokenStandard.STARKNET_ERC20 ? Chain.STARKNET : Chain.ETHEREUM;
            UUID underlying = standard == TokenStandard.ERC4626 ? deployedErc20(Chain.ETHEREUM) : null;

            AssetDeployment deployment =
                    assetDeploymentService.deploy(assetId, chain, Network.TESTNET, underlying, UUID.randomUUID());

            assertThat(deployment.getTokenDecimals()).as(standard.name()).isEqualTo(expected);
        }
    }

    private Asset asset(TokenStandard standard) {
        Asset asset = new Asset();
        asset.setId(UUID.randomUUID());
        asset.setName(standard.name() + " asset");
        asset.setTokenStandard(standard);
        when(assetRepository.findById(asset.getId())).thenReturn(Optional.of(asset));
        return asset;
    }

    /** An ERC-20 asset with a confirmed deployment on {@code chain}'s testnet: what a vault can hold. */
    private UUID deployedErc20(Chain chain) {
        Asset underlying = asset(TokenStandard.ERC20);
        AssetDeployment deployment = new AssetDeployment();
        deployment.setChain(chain);
        deployment.setNetwork(Network.TESTNET);
        deployment.setContractAddress("0x" + "ab".repeat(20));
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        lenient().when(assetDeploymentRepository.findByAssetId(underlying.getId())).thenReturn(List.of(deployment));
        return underlying.getId();
    }

    @Test
    @DisplayName("a vault records the underlying asset it was deployed with")
    void deploy_recordsTheVaultUnderlying() {
        Asset vault = asset(TokenStandard.ERC7540);
        UUID underlying = deployedErc20(Chain.ETHEREUM);
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(UUID.randomUUID());
            return deployment;
        });
        TransactionSynchronizationManager.initSynchronization();

        assetDeploymentService.deploy(vault.getId(), Chain.ETHEREUM, Network.TESTNET, underlying, UUID.randomUUID());

        var saved = org.mockito.ArgumentCaptor.forClass(de.makibytes.registerwerk.deployment.api.AssetVaultState.class);
        verify(vaultStateRepository).save(saved.capture());
        assertThat(saved.getValue().getAssetId()).isEqualTo(vault.getId());
        assertThat(saved.getValue().getUnderlyingAssetId()).isEqualTo(underlying);
    }

    @Test
    @DisplayName("a vault without a usable underlying is refused before a deployment row or transaction exists")
    void deploy_refusesAVaultWithoutUsableUnderlying() {
        UUID vault = asset(TokenStandard.ERC4626).getId();
        UUID actor = UUID.randomUUID();

        assertThatThrownBy(() -> assetDeploymentService.deploy(vault, Chain.ETHEREUM, Network.TESTNET, actor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("underlyingAssetId");

        UUID notErc20 = asset(TokenStandard.ERC3643).getId();
        assertThatThrownBy(() -> assetDeploymentService.deploy(
                vault, Chain.ETHEREUM, Network.TESTNET, notErc20, actor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be an ERC-20 asset");

        UUID elsewhere = deployedErc20(Chain.BASE);
        assertThatThrownBy(() -> assetDeploymentService.deploy(
                vault, Chain.ETHEREUM, Network.TESTNET, elsewhere, actor))
                .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class)
                .hasMessageContaining("no confirmed deployment on ETHEREUM");

        verify(assetDeploymentRepository, never()).save(any());
        verify(vaultStateRepository, never()).save(any());
        verify(tokenDeploymentPort, never()).deploy(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("an underlying asset is refused for a token that is not a vault")
    void deploy_refusesAnUnderlyingForOtherStandards() {
        UUID bond = asset(TokenStandard.ERC3525).getId();

        assertThatThrownBy(() -> assetDeploymentService.deploy(
                bond, Chain.ETHEREUM, Network.TESTNET, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Only ERC-4626 and ERC-7540");
        verify(assetDeploymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("deploy should reject confidential tokens on non-fhEVM L2 chains before persisting")
    void deploy_shouldRejectConfidentialTokensOnNewL2Chains() {
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.CONF_ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));

        assertThatThrownBy(() -> assetDeploymentService.deploy(
                assetId, Chain.ARBITRUM, Network.TESTNET, UUID.randomUUID()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("Confidential token deployment is not supported on ARBITRUM");

        verify(assetDeploymentRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("deploy refuses an EVM chain that is not confirmed to run Glamsterdam, before writing anything")
    void deploy_refusesEvmChainWithoutAmsterdamSupport() {
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(chainConfigRepository.findByIdentifierStartingWith("ARBITRUM_")).thenAnswer(invocation -> {
            ChainConfig config = new ChainConfig();
            config.setId(UUID.randomUUID());
            config.setIdentifier("ARBITRUM_SEPOLIA");
            config.setChainType(ChainConfig.ChainType.EVM);
            config.setNetworkType(ChainConfig.NetworkType.TESTNET);
            config.setEnabled(true);
            return List.of(config);
        });

        assertThatThrownBy(() -> assetDeploymentService.deploy(
                assetId, Chain.ARBITRUM, Network.TESTNET, UUID.randomUUID()))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("ARBITRUM_SEPOLIA")
                .hasMessageContaining("Glamsterdam");

        verify(assetDeploymentRepository, never()).save(any());
        verifyNoInteractions(tokenDeploymentPort);
    }

    @Test
    @DisplayName("deploy should still allow standard ERC-20 deployments on L2 chains confirmed for Glamsterdam")
    void deploy_shouldAllowStandardDeploymentsOnNewL2Chains() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(deploymentId);
            return deployment;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.ERC20), eq(Chain.ARBITRUM), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.ARBITRUM, Network.TESTNET, actorId);

        assertThat(result.getId()).isEqualTo(deploymentId);
        assertThat(result.getChain()).isEqualTo(Chain.ARBITRUM);
        assertThat(result.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.ERC20), eq(Chain.ARBITRUM), eq(Network.TESTNET), eq("configured-owner"));
        verify(eventPublisher).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("T3-19: a second deploy is refused while a PENDING or CONFIRMED row exists for (asset, chain)")
    void secondDeployRefusedWhilePending() {
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.existsByAssetIdAndChainConfigIdAndDeploymentStatusIn(eq(assetId), any(), any()))
                .thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> assetDeploymentService.deploy(
                        assetId, Chain.ARBITRUM, Network.TESTNET, UUID.randomUUID()))
                .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class)
                .hasMessageContaining("already has a pending or confirmed deployment");
        verify(assetDeploymentRepository, org.mockito.Mockito.never()).save(any(AssetDeployment.class));
    }

    @Test
    @DisplayName("deploy should allow confidential tokens on a chain with Zama's fhEVM")
    void deploy_shouldAllowConfidentialTokensOnFhevmChains() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.CONF_ERC20);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(deploymentId);
            return deployment;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.CONF_ERC20), eq(Chain.ETHEREUM), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.ETHEREUM, Network.TESTNET, actorId);

        assertThat(result.getChain()).isEqualTo(Chain.ETHEREUM);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.CONF_ERC20), eq(Chain.ETHEREUM), eq(Network.TESTNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("deploy should reject confidential tokens on a chain without Zama's fhEVM")
    void deploy_shouldRejectConfidentialTokensWithoutFhevm() {
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.CONF_ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));

        assertThatThrownBy(() -> assetDeploymentService.deploy(assetId, Chain.BASE, Network.TESTNET, UUID.randomUUID()))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("deploy should route SPL_2022 assets through the Token-2022 mint path")
    void deploy_shouldRouteSpl2022ThroughToken2022Path() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.SPL_2022);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(deploymentId);
            return deployment;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.SPL_2022), eq(Chain.SOLANA), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.SOLANA, Network.TESTNET, UUID.randomUUID());

        assertThat(result.getChain()).isEqualTo(Chain.SOLANA);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.SPL_2022), eq(Chain.SOLANA), eq(Network.TESTNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("deploy should route STARKNET_ERC20 assets through TokenDeploymentPort")
    void deploy_shouldRouteStarknetErc20ThroughStarknetTokenService() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.STARKNET_ERC20);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(deploymentId);
            return deployment;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.STARKNET_ERC20), eq(Chain.STARKNET), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.STARKNET, Network.TESTNET, actorId);

        assertThat(result.getChain()).isEqualTo(Chain.STARKNET);
        assertThat(result.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.STARKNET_ERC20), eq(Chain.STARKNET), eq(Network.TESTNET), eq("configured-owner"));
        verify(eventPublisher).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("deploy should route SOROBAN_RWA assets through TokenDeploymentPort")
    void deploy_shouldRouteSorobanRwaThroughTokenDeploymentPort() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.SOROBAN_RWA);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment deployment = invocation.getArgument(0);
            deployment.setId(deploymentId);
            return deployment;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.SOROBAN_RWA), eq(Chain.STELLAR), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.STELLAR, Network.TESTNET, actorId);

        assertThat(result.getChain()).isEqualTo(Chain.STELLAR);
        assertThat(result.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.SOROBAN_RWA), eq(Chain.STELLAR), eq(Network.TESTNET), eq("configured-owner"));
        verify(eventPublisher).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("deploy should reject unsupported standard on Starknet with a clear error message")
    void deploy_shouldRejectUnsupportedStandardOnStarknet() {
        UUID assetId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));

        assertThatThrownBy(() -> assetDeploymentService.deploy(
                assetId, Chain.STARKNET, Network.TESTNET, UUID.randomUUID()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("Starknet does not support token standard");
    }

    @Test
    @DisplayName("deploy should refuse STARKNET_ERC3525 on mainnet while compliance controls are pending (T1-03)")
    void deploy_shouldRejectStarknetErc3525OnMainnet() {
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.STARKNET_ERC3525);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));

        assertThatThrownBy(() -> assetDeploymentService.deploy(
                assetId, Chain.STARKNET, Network.MAINNET, UUID.randomUUID()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("Starknet ERC-3525 is not available on MAINNET")
                .hasMessageContaining("compliance controls pending");

        verify(assetDeploymentRepository, never()).save(any());
        verify(tokenDeploymentPort, never()).deploy(any(), any(), any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("deploy should allow STARKNET_ERC3525 on mainnet only with the explicit opt-out property")
    void deploy_shouldAllowStarknetErc3525OnMainnetWithOptOut() {
        AssetDeploymentService optedOut = new AssetDeploymentService(
                assetDeploymentRepository, assetRepository, eventPublisher, tokenDeploymentPort,
                erc3643DeploymentPort, blockchainClientRegistry, evmContractService, completionWriter,
                txProperties, chainConfigRepository,
                new EvmFinalityResolver(chainConfigRepository, txProperties), restClientBuilder,
                chainEffectRecorder, walletSigner, solanaFinalityReader, vaultAdminPort,
                vaultStateRepository, true);
        when(chainConfigRepository.findByIdentifierStartingWith("STARKNET_")).thenAnswer(invocation -> {
            ChainConfig config = new ChainConfig();
            config.setId(UUID.randomUUID());
            config.setIdentifier("STARKNET_MAINNET");
            config.setNetworkType(ChainConfig.NetworkType.MAINNET);
            config.setEnabled(true);
            return List.of(config);
        });
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.STARKNET_ERC3525);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            dep.setId(UUID.randomUUID());
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.STARKNET_ERC3525),
                eq(Chain.STARKNET), eq(Network.MAINNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = optedOut.deploy(
                assetId, Chain.STARKNET, Network.MAINNET, UUID.randomUUID());

        assertThat(result.getNetwork()).isEqualTo(Network.MAINNET);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.STARKNET_ERC3525),
                eq(Chain.STARKNET), eq(Network.MAINNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("deploy should route STARKNET_ERC3525 through TokenDeploymentPort")
    void deploy_shouldRouteStarknetErc3525ThroughCreateCairoErc3525() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.STARKNET_ERC3525);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            dep.setId(deploymentId);
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.STARKNET_ERC3525), eq(Chain.STARKNET), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.STARKNET, Network.TESTNET, UUID.randomUUID());

        assertThat(result.getChain()).isEqualTo(Chain.STARKNET);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.STARKNET_ERC3525), eq(Chain.STARKNET), eq(Network.TESTNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("deploy should route ERC3525 on EVM through TokenDeploymentPort")
    void deploy_shouldRouteErc3525ThroughDeploymentServiceStub() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC3525);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            dep.setId(deploymentId);
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.ERC3525), eq(Chain.ETHEREUM), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.ETHEREUM, Network.TESTNET, UUID.randomUUID());

        assertThat(result.getChain()).isEqualTo(Chain.ETHEREUM);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.ERC3525), eq(Chain.ETHEREUM), eq(Network.TESTNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("deploy should route DAML_BOND_FIXED on Canton through TokenDeploymentPort")
    void deploy_shouldRouteDamlBondFixedThroughCantonBondOperations() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.DAML_BOND_FIXED);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            dep.setId(deploymentId);
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.DAML_BOND_FIXED), eq(Chain.CANTON), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.CANTON, Network.TESTNET, UUID.randomUUID());

        assertThat(result.getChain()).isEqualTo(Chain.CANTON);
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.DAML_BOND_FIXED), eq(Chain.CANTON), eq(Network.TESTNET), eq("configured-owner"));
    }

    @Test
    @DisplayName("CANTON_TOKEN deploys on Canton and is refused on an EVM chain")
    void deploy_cantonTokenOnlyOnCanton() {
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.CANTON_TOKEN);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            dep.setId(UUID.randomUUID());
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.CANTON_TOKEN), eq(Chain.CANTON), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(assetId, Chain.CANTON, Network.TESTNET, UUID.randomUUID());

        assertThat(result.getTokenDecimals()).isZero();
        assertThatThrownBy(() -> assetDeploymentService.deploy(assetId, Chain.ETHEREUM, Network.TESTNET, UUID.randomUUID()))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("deploy should route SPL_2022_BOND through TokenDeploymentPort with SPL_2022_BOND standard")
    void deploy_shouldRouteSpl2022BondThroughSolanaTokenServiceWithExtensions() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.SPL_2022_BOND);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            dep.setId(deploymentId);
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.SPL_2022_BOND), eq(Chain.SOLANA), eq(Network.TESTNET), any()))
                .thenReturn(new CompletableFuture<>());

        AssetDeployment result = assetDeploymentService.deploy(
                assetId, Chain.SOLANA, Network.TESTNET, UUID.randomUUID());

        assertThat(result).isNotNull();
        verify(tokenDeploymentPort).deploy(eq(assetId), eq(TokenStandard.SPL_2022_BOND), eq(Chain.SOLANA), eq(Network.TESTNET), eq("configured-owner"));
    }

    // ── Regression coverage: syncFromChain/deploy no longer key confirmation on
    // ── receipt.getContractAddress() (always null for factory/CREATE2-pattern deployments) ──

    @Test
    @DisplayName("deploy should mark CONFIRMED immediately and publish an audit event when the " +
            "deployment port already resolves a real contract address")
    void deploy_whenCompleteMarksConfirmed_whenAddressIsPresent() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            if (dep.getId() == null) {
                dep.setId(deploymentId);
            }
            return dep;
        });
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.ERC20), eq(Chain.ETHEREUM), eq(Network.TESTNET), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        new TokenDeploymentResult("0xtxhash", "0xdeadbeef00000000000000000000000000000001")));

        assetDeploymentService.deploy(assetId, Chain.ETHEREUM, Network.TESTNET, actorId);

        verify(completionWriter).markSubmitted(eq(deploymentId), eq(actorId),
                eq(new TokenDeploymentResult("0xtxhash", "0xdeadbeef00000000000000000000000000000001")));
    }

    @Test
    @DisplayName("deploy should mark FAILED and publish an audit event when the deployment tx errors")
    void deploy_whenCompleteMarksFailed_onException() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);

        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetDeploymentRepository.save(any(AssetDeployment.class))).thenAnswer(invocation -> {
            AssetDeployment dep = invocation.getArgument(0);
            if (dep.getId() == null) {
                dep.setId(deploymentId);
            }
            return dep;
        });
        CompletableFuture<TokenDeploymentResult> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("boom"));
        when(tokenDeploymentPort.deploy(eq(assetId), eq(TokenStandard.ERC20), eq(Chain.ETHEREUM), eq(Network.TESTNET), any()))
                .thenReturn(failed);

        UUID actorId = UUID.randomUUID();
        assetDeploymentService.deploy(assetId, Chain.ETHEREUM, Network.TESTNET, actorId);

        verify(completionWriter).markFailed(eq(deploymentId), eq(actorId), any(Throwable.class));
    }

    @Test
    @DisplayName("syncFromChain should mark FAILED on a reverted receipt, not merely a missing contractAddress")
    void syncFromChain_marksFailed_whenReceiptReverted() throws java.io.IOException {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);

        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x0"); // reverted
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.FAILED);
        verify(eventPublisher).publishEvent(any(DeploymentFailedEvent.class));
    }

    @Test
    @DisplayName("syncFromChain should mark CONFIRMED and extract the token address from event logs " +
            "when the receipt succeeded but has no top-level contractAddress (factory-pattern deploy)")
    void syncFromChain_marksConfirmed_extractingAddressFromEventLogs() throws java.io.IOException {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));

        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);

        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1"); // success — but no top-level contractAddress, since `to` was the factory
        receipt.setBlockNumber("0x64"); // block 100
        receipt.setBlockHash("0xblock100");
        String topicSig = "0x6dbd710b12fc5c591558b1a7efe731f603e284d205a1ebd725bf875fb74b93e0";
        String tokenAddress = "0x" + "ab".repeat(20); // 20-byte address, 40 hex chars
        String tokenAddressTopic = "0x" + "0".repeat(24) + tokenAddress.substring(2); // left-padded to 32 bytes
        Log log = new Log();
        log.setTopics(Arrays.asList(
                topicSig,
                "0x" + "1".repeat(64), // assetId (topics[1]) — value irrelevant to extraction
                "0x" + "0".repeat(64), // tokenType (topics[2]) — value irrelevant to extraction
                tokenAddressTopic      // tokenAddress (topics[3])
        ));
        receipt.setLogs(List.of(log));
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        // ETHEREUM's configured depth (see application.yml) is 12; block 100 seen at head 111
        // gives exactly 12 confirmations (111 - 100 + 1).
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(111));
        txProperties.setDefaultConfirmations(12);
        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.CONFIRMED);
        assertThat(deployment.getContractAddress()).isEqualTo(tokenAddress);
        assertThat(deployment.getBlockHash()).isEqualTo("0xblock100");
        assertThat(deployment.getBlockNumber()).isEqualTo(100L);
        verify(eventPublisher).publishEvent(any(DeploymentConfirmedEvent.class));
        verify(chainEffectRecorder).recordFinalized(any());
    }

    @Test
    @DisplayName("T1-07: a confirmed ERC-7540 vault deployment gets its dealing cut-off sent after the commit — "
            + "and a failure of that call never undoes the confirmation")
    void syncFromChain_erc7540_configuresDealingCutoffAfterCommit() throws java.io.IOException {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC7540);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64");
        receipt.setBlockHash("0xblock100");
        String vaultAddress = "0x" + "cd".repeat(20);
        Log log = new Log();
        log.setTopics(Arrays.asList(
                "0x6ecb33fa2b84d1b3c0a4fad78bf5bcc3284bfa6a8e3fcdcb41318f27ef86548c",
                "0x" + "1".repeat(64), "0x" + "0".repeat(64),
                "0x" + "0".repeat(24) + vaultAddress.substring(2)));
        receipt.setLogs(List.of(log));
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(111));
        txProperties.setDefaultConfirmations(12);
        TransactionSynchronizationManager.initSynchronization();
        org.mockito.Mockito.doThrow(new IllegalStateException("signer unavailable"))
                .when(vaultAdminPort).configureDealingCutoffAfterDeployment(deploymentId);

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.CONFIRMED);
        // not before the commit: the confirmation (chainConfigId, block) must be durable first
        verify(vaultAdminPort, never()).configureDealingCutoffAfterDeployment(any());
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());
        verify(vaultAdminPort).configureDealingCutoffAfterDeployment(deploymentId);
    }

    @Test
    @DisplayName("T1-07: a confirmed non-vault deployment is never touched by the dealing cut-off hook")
    void syncFromChain_erc20_doesNotConfigureDealingCutoff() throws java.io.IOException {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.ERC20);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64");
        receipt.setBlockHash("0xblock100");
        String tokenAddress = "0x" + "ab".repeat(20);
        Log log = new Log();
        log.setTopics(Arrays.asList(
                "0x6dbd710b12fc5c591558b1a7efe731f603e284d205a1ebd725bf875fb74b93e0",
                "0x" + "1".repeat(64), "0x" + "0".repeat(64),
                "0x" + "0".repeat(24) + tokenAddress.substring(2)));
        receipt.setLogs(List.of(log));
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(111));
        txProperties.setDefaultConfirmations(12);
        TransactionSynchronizationManager.initSynchronization();

        assetDeploymentService.syncFromChain(deploymentId);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCommit());

        verify(vaultAdminPort, never()).configureDealingCutoffAfterDeployment(any());
    }

    @Test
    @DisplayName("syncFromChain extracts the token address for a confidential ERC-3643 deployment from " +
            "ConfidentialTokenDeployed event logs (EwpgConfidentialFactory has no top-level contractAddress " +
            "capture, unlike the plaintext T-REX factory path)")
    void syncFromChain_marksConfirmed_extractingConfidentialErc3643AddressFromEventLogs() throws java.io.IOException {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setTokenStandard(TokenStandard.CONF_ERC3643);
        when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));

        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);

        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64");
        receipt.setBlockHash("0xblock100");
        String topicSig = de.makibytes.registerwerk.blockchain.api.ConfidentialTokenEvents.TOKEN_DEPLOYED_TOPIC;
        String tokenAddress = "0x" + "cd".repeat(20);
        String tokenAddressTopic = "0x" + "0".repeat(24) + tokenAddress.substring(2);
        Log log = new Log();
        log.setTopics(Arrays.asList(
                topicSig,
                "0x" + "1".repeat(64), // assetId (topics[1])
                "0x" + "0".repeat(64), // tokenType (topics[2]) — CONFIDENTIAL_ERC3643
                tokenAddressTopic      // tokenAddress (topics[3])
        ));
        receipt.setLogs(List.of(log));
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(111));
        txProperties.setDefaultConfirmations(12);
        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.CONFIRMED);
        assertThat(deployment.getContractAddress()).isEqualTo(tokenAddress);
    }

    @Test
    void syncFromChainRefusesFinalConfirmationWithoutChainConfigProvenance() throws java.io.IOException {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));

        when(chainConfigRepository.findByIdentifierStartingWith("ETHEREUM_"))
                .thenReturn(List.of());

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        verify(eventPublisher, never()).publishEvent(any(DeploymentConfirmedEvent.class));
        verify(chainEffectRecorder, never()).recordFinalized(any());
    }

    @Test
    @DisplayName("syncFromChain journals a DEPLOYMENT_CONFIRMED chain effect when the chain identifier resolves")
    void syncFromChain_marksConfirmed_journalsChainEffectWhenChainConfigResolves() throws java.io.IOException {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setContractAddress("0xalreadyknown");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));

        de.makibytes.registerwerk.chain.api.ChainConfig chainConfig = new de.makibytes.registerwerk.chain.api.ChainConfig();
        UUID chainConfigId = UUID.randomUUID();
        org.springframework.test.util.ReflectionTestUtils.setField(chainConfig, "id", chainConfigId);
        deployment.setChainConfigId(chainConfigId);
        chainConfig.setEnabled(true);
        chainConfig.setIdentifier("ETHEREUM_SEPOLIA");
        chainConfig.setNetworkType(ChainConfig.NetworkType.TESTNET);
        when(chainConfigRepository.findById(chainConfigId)).thenReturn(Optional.of(chainConfig));

        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier("ETHEREUM_SEPOLIA")).thenReturn(web3j);
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64"); // block 100
        receipt.setBlockHash("0xblock100");
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(111));
        txProperties.setDefaultConfirmations(12);

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getChainConfigId()).isEqualTo(chainConfigId);
        ArgumentCaptor<de.makibytes.registerwerk.finality.api.ChainEffectDescriptor> captor =
                ArgumentCaptor.forClass(de.makibytes.registerwerk.finality.api.ChainEffectDescriptor.class);
        verify(chainEffectRecorder).recordFinalized(captor.capture());
        assertThat(captor.getValue().chainConfigId()).isEqualTo(chainConfigId);
        assertThat(captor.getValue().blockNumber()).isEqualTo(100L);
        assertThat(captor.getValue().effectType()).isEqualTo("DEPLOYMENT_CONFIRMED");
        assertThat(captor.getValue().entityId()).isEqualTo(deploymentId);
    }

    @Test
    @DisplayName("a deployment confirmation is not published when its compensation journal write fails")
    void syncFromChain_propagatesJournalFailureBeforePublishingConfirmation() throws java.io.IOException {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setContractAddress("0xalreadyknown");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));

        ChainConfig chainConfig = new ChainConfig();
        org.springframework.test.util.ReflectionTestUtils.setField(chainConfig, "id", UUID.randomUUID());
        UUID chainConfigId = (UUID) org.springframework.test.util.ReflectionTestUtils.getField(chainConfig, "id");
        deployment.setChainConfigId(chainConfigId);
        chainConfig.setEnabled(true);
        chainConfig.setIdentifier("ETHEREUM_SEPOLIA");
        chainConfig.setNetworkType(ChainConfig.NetworkType.TESTNET);
        when(chainConfigRepository.findById(chainConfigId)).thenReturn(Optional.of(chainConfig));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, Answers.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier("ETHEREUM_SEPOLIA")).thenReturn(web3j);
        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64");
        receipt.setBlockHash("0xblock100");
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(111));
        txProperties.setDefaultConfirmations(12);
        when(chainEffectRecorder.recordFinalized(any())).thenThrow(new IllegalStateException("journal unavailable"));

        assertThatThrownBy(() -> assetDeploymentService.syncFromChain(deploymentId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("journal unavailable");

        verify(assetDeploymentRepository).save(deployment);
        verify(chainEffectRecorder).recordFinalized(any());
        verify(eventPublisher, never()).publishEvent(any(DeploymentConfirmedEvent.class));
    }

    @Test
    @DisplayName("syncFromChain should stay PENDING (recording the baseline block) when mined but "
            + "below the configured confirmation depth")
    void syncFromChain_staysPending_belowConfirmationDepth() throws java.io.IOException {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, Answers.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);

        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64"); // block 100
        receipt.setBlockHash("0xblock100");
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));
        // Only 3 confirmations (102 - 100 + 1) — below the default 12.
        when(web3j.ethBlockNumber().send().getBlockNumber()).thenReturn(BigInteger.valueOf(102));
        txProperties.setDefaultConfirmations(12);

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        assertThat(deployment.getBlockHash()).isEqualTo("0xblock100");
        assertThat(deployment.getBlockNumber()).isEqualTo(100L);
        verify(eventPublisher, never()).publishEvent(any(DeploymentConfirmedEvent.class));
    }

    @Test
    @DisplayName("syncFromChain should clear the recorded block and stay PENDING when a previously-seen "
            + "block hash no longer matches — the deployment tx was reorged out")
    void syncFromChain_clearsBlockAndStaysPending_onReorgMismatch() throws java.io.IOException {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.ETHEREUM);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xtxhash");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        deployment.setBlockHash("0xblock100a"); // recorded on an earlier poll
        deployment.setBlockNumber(100L);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Web3j web3j = org.mockito.Mockito.mock(Web3j.class, Answers.RETURNS_DEEP_STUBS);
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString())).thenReturn(web3j);

        TransactionReceipt receipt = new TransactionReceipt();
        receipt.setStatus("0x1");
        receipt.setBlockNumber("0x64"); // still block 100
        receipt.setBlockHash("0xblock100b"); // different hash — reorged
        when(web3j.ethGetTransactionReceipt("0xtxhash").send().getTransactionReceipt())
                .thenReturn(Optional.of(receipt));

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        assertThat(deployment.getBlockHash()).isNull();
        assertThat(deployment.getBlockNumber()).isNull();
        // Never reaches confirmations()/ethBlockNumber() — the mismatch short-circuits first.
        verify(web3j, never()).ethBlockNumber();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("syncFromChain (Starknet) confirms the deployment once the tx reaches ACCEPTED_ON_L1")
    void syncFromChain_confirmsStarknetDeployment_onAcceptedOnL1() {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.STARKNET);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xstarknettx");
        deployment.setContractAddress("0xudcaddress");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        ChainConfig starknetChain = new ChainConfig();
        starknetChain.setRpcUrl(STARKNET_RPC_URL);
        starknetChain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STARKNET))
                .thenReturn(List.of(starknetChain));

        mockServer.expect(requestTo(STARKNET_RPC_URL))
                .andRespond(withSuccess(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"finality_status\":\"ACCEPTED_ON_L1\",\"execution_status\":\"SUCCEEDED\"}}",
                        MediaType.APPLICATION_JSON));

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.CONFIRMED);
        verify(eventPublisher).publishEvent(any(DeploymentConfirmedEvent.class));
        mockServer.verify();
    }

    @Test
    @DisplayName("syncFromChain (Starknet) marks FAILED when the tx is REJECTED")
    void syncFromChain_marksStarknetDeploymentFailed_onRejected() {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.STARKNET);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xstarknettx");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        ChainConfig starknetChain = new ChainConfig();
        starknetChain.setRpcUrl(STARKNET_RPC_URL);
        starknetChain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STARKNET))
                .thenReturn(List.of(starknetChain));

        mockServer.expect(requestTo(STARKNET_RPC_URL))
                .andRespond(withSuccess(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"finality_status\":\"REJECTED\"}}",
                        MediaType.APPLICATION_JSON));

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.FAILED);
        verify(eventPublisher).publishEvent(any(DeploymentFailedEvent.class));
        mockServer.verify();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "reverted at {0} -> {1}")
    @org.junit.jupiter.params.provider.CsvSource({
            "ACCEPTED_ON_L1, FAILED",
            "ACCEPTED_ON_L2, FAILED",
            "PRE_CONFIRMED,  PENDING"})
    @DisplayName("syncFromChain (Starknet): a REVERTED transaction deployed nothing and is never CONFIRMED")
    void syncFromChain_starknetRevertedIsNeverConfirmed(String finality, AssetDeployment.DeploymentStatus expected) {
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setChain(Chain.STARKNET);
        deployment.setNetwork(Network.TESTNET);
        deployment.setDeployedByTx("0xstarknettx");
        deployment.setContractAddress("0xudcaddress");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        ChainConfig starknetChain = new ChainConfig();
        starknetChain.setRpcUrl(STARKNET_RPC_URL);
        starknetChain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STARKNET))
                .thenReturn(List.of(starknetChain));
        mockServer.expect(requestTo(STARKNET_RPC_URL))
                .andRespond(withSuccess("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"finality_status\":\""
                        + finality + "\",\"execution_status\":\"REVERTED\",\"failure_reason\":\"x\"}}",
                        MediaType.APPLICATION_JSON));

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus()).isEqualTo(expected);
        verify(eventPublisher, org.mockito.Mockito.never()).publishEvent(any(DeploymentConfirmedEvent.class));
    }

    @Test
    @DisplayName("syncFromChain (Solana) confirms only finalized successful signatures and journals their slot incarnation")
    void syncFromChain_confirmsFinalizedSolanaDeploymentWithCompensableProvenance() {
        UUID deploymentId = UUID.randomUUID();
        UUID chainConfigId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(UUID.randomUUID());
        deployment.setChain(Chain.SOLANA);
        deployment.setNetwork(Network.TESTNET);
        deployment.setChainConfigId(chainConfigId);
        deployment.setContractAddress("MintAddress");
        deployment.setDeployedByTx("SolanaSignature");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        when(assetDeploymentRepository.findById(deploymentId)).thenReturn(Optional.of(deployment));
        when(solanaFinalityReader.read(chainConfigId, "SolanaSignature"))
                .thenReturn(de.makibytes.registerwerk.blockchain.api.SolanaFinalityReader.Result
                        .finalized(401_234_567L, "FinalizedBlockHash"));

        assetDeploymentService.syncFromChain(deploymentId);

        assertThat(deployment.getDeploymentStatus())
                .isEqualTo(AssetDeployment.DeploymentStatus.CONFIRMED);
        assertThat(deployment.getBlockNumber()).isEqualTo(401_234_567L);
        assertThat(deployment.getBlockHash()).isEqualTo("FinalizedBlockHash");
        verify(chainEffectRecorder).recordFinalized(any());
        verify(eventPublisher).publishEvent(any(DeploymentConfirmedEvent.class));
    }

    @Test
    @DisplayName("pollPendingDeploymentConfirmations syncs every PENDING deployment with an on-chain tx, "
            + "isolating one failure from the rest")
    void pollPendingDeploymentConfirmations_syncsAllPendingDeployments() {
        UUID okDeploymentId = UUID.randomUUID();
        AssetDeployment ok = new AssetDeployment();
        ok.setId(okDeploymentId);
        ok.setChain(Chain.STARKNET);
        ok.setNetwork(Network.TESTNET);
        ok.setDeployedByTx("0xok");
        ok.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        UUID brokenDeploymentId = UUID.randomUUID();
        AssetDeployment broken = new AssetDeployment();
        broken.setId(brokenDeploymentId);
        broken.setChain(Chain.ETHEREUM);
        broken.setNetwork(Network.TESTNET);
        broken.setDeployedByTx("0xbroken");
        broken.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);

        when(assetDeploymentRepository.findByDeploymentStatusAndDeployedByTxIsNotNull(
                AssetDeployment.DeploymentStatus.PENDING)).thenReturn(List.of(broken, ok));
        // "broken": simulate an unexpected RPC failure for the EVM path so we can prove one
        // deployment failing doesn't stop the rest of the batch from being polled.
        when(blockchainClientRegistry.getEvmClientByIdentifier(anyString()))
                .thenThrow(new RuntimeException("RPC down"));

        ChainConfig starknetChain = new ChainConfig();
        starknetChain.setRpcUrl(STARKNET_RPC_URL);
        starknetChain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STARKNET))
                .thenReturn(List.of(starknetChain));
        mockServer.expect(requestTo(STARKNET_RPC_URL))
                .andRespond(withSuccess(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"finality_status\":\"ACCEPTED_ON_L1\",\"execution_status\":\"SUCCEEDED\"}}",
                        MediaType.APPLICATION_JSON));

        assetDeploymentService.pollPendingDeploymentConfirmations();

        assertThat(ok.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.CONFIRMED);
        assertThat(broken.getDeploymentStatus()).isEqualTo(AssetDeployment.DeploymentStatus.PENDING);
        mockServer.verify();
    }
}
