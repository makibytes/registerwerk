package de.makibytes.registerwerk.unit;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import static org.mockito.Mockito.verify;

import static org.mockito.Mockito.never;

import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.EvmContractService;
import de.makibytes.registerwerk.blockchain.api.DurableEvmTransactionGateway;
import de.makibytes.registerwerk.blockchain.api.ZamaRelayerClient;
import de.makibytes.registerwerk.blockchain.internal.TokenAdminService;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.wallet.api.EvmSigner;
import de.makibytes.registerwerk.wallet.internal.SoftwareEvmSigner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.web3j.abi.datatypes.Function;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@DisplayName("TokenAdminService unit tests — rejection paths for new token standards")
class TokenAdminServiceTest {

    @Mock private AssetDeploymentRepository deploymentRepository;
    @Mock private AssetLookupPort assetLookupPort;
    @Mock private BlockchainClientRegistry clientRegistry;
    @Mock private EvmContractService evmContractService;
    @Mock private DurableEvmTransactionGateway durableTransactions;
    @Mock private BlockchainTransactionService txService;
    @Mock private de.makibytes.registerwerk.travelrule.api.TravelRuleGate travelRuleGate;
    @Mock private HolderBlockGate holderBlockGate;
    @Mock private de.makibytes.registerwerk.kyc.api.OutboundDestinationGate destinationGate;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private ZamaRelayerClient zamaRelayerClient;
    @Mock private de.makibytes.registerwerk.blockchain.internal.SolanaTokenAdminService solanaTokenAdminService;

    @InjectMocks
    private TokenAdminService tokenAdminService;

    private AssetDeployment deploymentFor(UUID assetId, TokenStandard standard) {
        UUID depId = UUID.randomUUID();
        AssetDeployment dep = new AssetDeployment();
        dep.setId(depId);
        dep.setAssetId(assetId);
        dep.setChainConfigId(UUID.randomUUID());
        dep.setChain(Chain.ETHEREUM);
        dep.setNetwork(Network.TESTNET);
        dep.setContractAddress("0x" + "a".repeat(40));
        dep.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);

        when(deploymentRepository.findById(depId)).thenReturn(Optional.of(dep));
        // Not every route reads the asset: the Solana mint leaves that to the SPL service.
        org.mockito.Mockito.lenient().when(assetLookupPort.findById(assetId)).thenReturn(
                Optional.of(new AssetLookupPort.AssetInfo(assetId, "Test Asset", null, standard, null, null, null, "AST-001", null)));
        return dep;
    }

    @Test
    @DisplayName("pause on ERC-3525 deployment routes callers to Erc3525AdminService")
    void pause_rejectsErc3525WithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC3525);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Erc3525AdminService");
    }

    @Test
    @DisplayName("pause on ERC-4626 deployment routes callers to Erc4626AdminService")
    void pause_rejectsErc4626WithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC4626);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Erc4626AdminService");
    }

    @Test
    @DisplayName("pause on ERC-7540 deployment routes callers to Erc7540AdminService")
    void pause_rejectsErc7540WithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC7540);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Erc7540AdminService");
    }

    @Test
    @DisplayName("pause on DAML_BOND_FIXED routes callers to CantonBondOperations")
    void pause_rejectsDamlBondWithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.DAML_BOND_FIXED);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CantonBondOperations");
    }

    @Test
    @DisplayName("pause on SPL_2022_BOND routes callers to SolanaTokenAdminService")
    void pause_rejectsSpl2022BondWithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.SPL_2022_BOND);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("SolanaTokenAdminService");
    }

    @Test
    @DisplayName("pause on SPL_2022_CONFIDENTIAL routes callers to SolanaTokenAdminService")
    void pause_rejectsSpl2022ConfidentialWithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.SPL_2022_CONFIDENTIAL);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("SolanaTokenAdminService");
    }

    @Test
    @DisplayName("pause on STARKNET_ERC3525 routes callers to Erc3525AdminService")
    void pause_rejectsStarknetErc3525WithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.STARKNET_ERC3525);
        assertThatThrownBy(() -> tokenAdminService.pause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Erc3525AdminService");
    }

    @Test
    @DisplayName("setSupplyCap works on ERC-20 (the general path still operates correctly)")
    void setSupplyCap_doesNotRejectErc20() {
        UUID assetId = UUID.randomUUID();
        UUID depId = UUID.randomUUID();

        AssetDeployment dep = new AssetDeployment();
        dep.setId(depId);
        dep.setAssetId(assetId);
        dep.setChainConfigId(UUID.randomUUID());
        dep.setChain(Chain.ETHEREUM);
        dep.setNetwork(Network.TESTNET);
        dep.setContractAddress("0x" + "b".repeat(40));

        when(deploymentRepository.findById(depId)).thenReturn(Optional.of(dep));
        when(assetLookupPort.findById(assetId)).thenReturn(
                Optional.of(new AssetLookupPort.AssetInfo(assetId, "ERC-20 Asset", null, TokenStandard.ERC20, null, null, null, "AST-002", null)));
        when(durableTransactions.submit(org.mockito.ArgumentMatchers.any(UUID.class), eq(WalletRole.TOKEN_AGENT),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(Function.class),
                org.mockito.ArgumentMatchers.any()))
                .thenReturn("0x" + "c".repeat(64));
        when(txService.record(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(UUID.randomUUID());

        tokenAdminService.setSupplyCap(depId, BigInteger.valueOf(1000), UUID.randomUUID(), "REGISTRY_ADMIN");
    }

    // ── ERC-1155 id-aware forced-transfer/force-burn guards ─────────────────

    @Test
    @DisplayName("forcedTransfer rejects ERC-1155 (would silently target token id 0) and points to forcedTransferSingle")
    void forcedTransfer_rejectsErc1155WithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC1155);

        assertThatThrownBy(() -> tokenAdminService.forcedTransfer(
                dep.getId(), "0x" + "1".repeat(40), "0x" + "2".repeat(40), BigInteger.TEN, "Court order",
                UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("forcedTransferSingle");
    }

    @Test
    @DisplayName("forceBurn rejects ERC-1155 (would silently target token id 0) and points to forceBurnSingle")
    void forceBurn_rejectsErc1155WithClearMessage() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC1155);

        assertThatThrownBy(() -> tokenAdminService.forceBurn(
                dep.getId(), "0x" + "1".repeat(40), BigInteger.TEN, "Court order",
                UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("forceBurnSingle");
    }

    @Test
    @DisplayName("forced ops can never target ERC-7540 vault custody: vault standards are refused before submission")
    void forceBurn_rejectsErc7540VaultCustody() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC7540);

        assertThatThrownBy(() -> tokenAdminService.forceBurn(
                dep.getId(), dep.getContractAddress().toUpperCase().replace("0X", "0x"), BigInteger.TEN,
                "Court order", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Erc7540AdminService");
    }

    // ── confidentialForceBurn ────────────────────────────────────────────────

    @Test
    @DisplayName("confidentialForceBurn rejects non-confidential token standards")
    void confidentialForceBurn_rejectsNonConfidentialStandard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);

        assertThatThrownBy(() -> tokenAdminService.confidentialForceBurn(
                dep.getId(), "0x" + "1".repeat(40), BigInteger.TEN, "eWpG §26", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialForceBurn requires a configured Zama relayer sidecar")
    void confidentialForceBurn_requiresConfiguredRelayer() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC20);
        when(zamaRelayerClient.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> tokenAdminService.confidentialForceBurn(
                dep.getId(), "0x" + "1".repeat(40), BigInteger.TEN, "eWpG §26", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("relayer");
    }

    @Test
    @DisplayName("confidentialForceBurn encrypts the amount via the relayer and submits confidentialBurn")
    void confidentialForceBurn_encryptsAndSubmits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        EvmSigner creds = new SoftwareEvmSigner(Credentials.create(ECKeyPair.create(BigInteger.TWO)));

        when(zamaRelayerClient.isConfigured()).thenReturn(true);
        when(evmContractService.signer(any(de.makibytes.registerwerk.chain.api.ChainDescriptor.class), any(WalletRole.class))).thenReturn(creds);
        when(zamaRelayerClient.encryptInput(any(), any(), any())).thenReturn(
                new ZamaRelayerClient.EncryptedInput("0x" + "aa".repeat(32), "0x" + "bb".repeat(10)));
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "c".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialForceBurn(
                dep.getId(), "0x" + "1".repeat(40), BigInteger.TEN, "eWpG §26", UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    // ── confidentialForcedTransfer ───────────────────────────────────────────

    @Test
    @DisplayName("confidentialForcedTransfer rejects non-CONF_ERC3643 standards (no forced transfer on Confidential ERC-20)")
    void confidentialForcedTransfer_rejectsNonConfidentialErc3643Standard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC20);

        assertThatThrownBy(() -> tokenAdminService.confidentialForcedTransfer(
                dep.getId(), "0x" + "1".repeat(40), "0x" + "2".repeat(40), BigInteger.TEN, "BaFin Bescheid",
                UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialForcedTransfer requires a configured Zama relayer sidecar")
    void confidentialForcedTransfer_requiresConfiguredRelayer() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        when(zamaRelayerClient.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> tokenAdminService.confidentialForcedTransfer(
                dep.getId(), "0x" + "1".repeat(40), "0x" + "2".repeat(40), BigInteger.TEN, "BaFin Bescheid",
                UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("relayer");
    }

    @Test
    @DisplayName("confidentialForcedTransfer encrypts the amount via the relayer and submits forceConfidentialTransferFrom")
    void confidentialForcedTransfer_encryptsAndSubmits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        EvmSigner creds = new SoftwareEvmSigner(Credentials.create(ECKeyPair.create(BigInteger.TWO)));

        when(zamaRelayerClient.isConfigured()).thenReturn(true);
        when(evmContractService.signer(any(de.makibytes.registerwerk.chain.api.ChainDescriptor.class), any(WalletRole.class))).thenReturn(creds);
        when(zamaRelayerClient.encryptInput(any(), any(), any())).thenReturn(
                new ZamaRelayerClient.EncryptedInput("0x" + "aa".repeat(32), "0x" + "bb".repeat(10)));
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "9".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialForcedTransfer(
                dep.getId(), "0x" + "1".repeat(40), "0x" + "2".repeat(40), BigInteger.TEN, "BaFin Bescheid",
                UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    // ── mint on Solana ───────────────────────────────────────────────────────

    @Test
    @DisplayName("mint on a Solana deployment screens the wallet, issues there and records the signature")
    void mint_onSolanaGoesThroughTheSplService() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.SPL_2022_BOND);
        dep.setChain(Chain.SOLANA);
        String wallet = "7xKXtg2CW87d97TXJSDpbD5jBkheTqA83TZRuJosgAsU";
        when(solanaTokenAdminService.mintToHolder(dep.getId(), wallet, BigInteger.TEN)).thenReturn("signature");
        UUID recorded = UUID.randomUUID();
        when(txService.record(eq("signature"), eq("solanaMint"), eq(dep.getId()), eq(assetId), eq("SOLANA"),
                eq("TESTNET"), any(), any())).thenReturn(recorded);

        UUID txId = tokenAdminService.mint(dep.getId(), wallet, BigInteger.TEN, UUID.randomUUID(), "ISSUER");

        assertThat(txId).isEqualTo(recorded);
        var order = org.mockito.Mockito.inOrder(destinationGate, solanaTokenAdminService);
        order.verify(destinationGate).require(assetId, wallet, "mint");
        order.verify(solanaTokenAdminService).mintToHolder(dep.getId(), wallet, BigInteger.TEN);
        verifyNoInteractions(durableTransactions);
    }

    @Test
    @DisplayName("mint on Solana stops at a refused destination")
    void mint_onSolanaRefusedDestinationSignsNothing() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.SPL_2022_BOND);
        dep.setChain(Chain.SOLANA);
        when(destinationGate.require(assetId, "stranger", "mint"))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("not a holder"));

        assertThatThrownBy(() -> tokenAdminService.mint(
                dep.getId(), "stranger", BigInteger.ONE, UUID.randomUUID(), "ISSUER"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        verifyNoInteractions(solanaTokenAdminService);
    }

    // ── confidentialMint ─────────────────────────────────────────────────────

    @Test
    @DisplayName("confidentialMint rejects non-confidential token standards")
    void confidentialMint_rejectsNonConfidentialStandard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);

        assertThatThrownBy(() -> tokenAdminService.confidentialMint(
                dep.getId(), "0x" + "2".repeat(40), BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialMint requires a configured Zama relayer sidecar")
    void confidentialMint_requiresConfiguredRelayer() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC20);
        when(zamaRelayerClient.isConfigured()).thenReturn(false);

        assertThatThrownBy(() -> tokenAdminService.confidentialMint(
                dep.getId(), "0x" + "2".repeat(40), BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("relayer");
    }

    @Test
    @DisplayName("confidentialMint encrypts the amount via the relayer and submits confidentialMint")
    void confidentialMint_encryptsAndSubmits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        EvmSigner creds = new SoftwareEvmSigner(Credentials.create(ECKeyPair.create(BigInteger.TWO)));

        when(zamaRelayerClient.isConfigured()).thenReturn(true);
        when(evmContractService.signer(any(de.makibytes.registerwerk.chain.api.ChainDescriptor.class), any(WalletRole.class))).thenReturn(creds);
        when(zamaRelayerClient.encryptInput(any(), any(), any())).thenReturn(
                new ZamaRelayerClient.EncryptedInput("0x" + "aa".repeat(32), "0x" + "bb".repeat(10)));
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "d".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialMint(
                dep.getId(), "0x" + "2".repeat(40), BigInteger.TEN, UUID.randomUUID(), "ISSUER");

        assertThat(txId).isNotNull();
    }

    // ── confidentialAddViewer / confidentialRemoveViewer ─────────────────────

    @Test
    @DisplayName("confidentialAddViewer rejects non-confidential token standards")
    void confidentialAddViewer_rejectsNonConfidentialStandard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC721);

        assertThatThrownBy(() -> tokenAdminService.confidentialAddViewer(
                dep.getId(), "0x" + "3".repeat(40), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialAddViewer submits an addViewer call for confidential standards")
    void confidentialAddViewer_submits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC20);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "e".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialAddViewer(
                dep.getId(), "0x" + "3".repeat(40), UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    @Test
    @DisplayName("confidentialRemoveViewer rejects non-confidential token standards")
    void confidentialRemoveViewer_rejectsNonConfidentialStandard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC1155);

        assertThatThrownBy(() -> tokenAdminService.confidentialRemoveViewer(
                dep.getId(), "0x" + "4".repeat(40), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialRemoveViewer submits a removeViewer call for confidential standards")
    void confidentialRemoveViewer_submits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "f".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialRemoveViewer(
                dep.getId(), "0x" + "4".repeat(40), UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    // ── confidentialPause / confidentialUnpause / confidentialSetAddressFrozen ──

    @Test
    @DisplayName("confidentialPause rejects non-CONF_ERC3643 standards (CONF_ERC20 has no pause concept)")
    void confidentialPause_rejectsNonConfidentialErc3643Standard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC20);

        assertThatThrownBy(() -> tokenAdminService.confidentialPause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialPause submits a pause call for CONF_ERC3643")
    void confidentialPause_submits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "1".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialPause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    @Test
    @DisplayName("confidentialUnpause rejects non-CONF_ERC3643 standards")
    void confidentialUnpause_rejectsNonConfidentialErc3643Standard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);

        assertThatThrownBy(() -> tokenAdminService.confidentialUnpause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialUnpause submits an unpause call for CONF_ERC3643")
    void confidentialUnpause_submits() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "2".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialUnpause(dep.getId(), UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    @Test
    @DisplayName("confidentialSetAddressFrozen rejects non-CONF_ERC3643 standards")
    void confidentialSetAddressFrozen_rejectsNonConfidentialErc3643Standard() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC20);

        assertThatThrownBy(() -> tokenAdminService.confidentialSetAddressFrozen(
                dep.getId(), "0x" + "5".repeat(40), true, UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("confidentialSetAddressFrozen(true) submits a freeze call for CONF_ERC3643")
    void confidentialSetAddressFrozen_freezes() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "3".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialSetAddressFrozen(
                dep.getId(), "0x" + "5".repeat(40), true, UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    @Test
    @DisplayName("confidentialSetAddressFrozen(false) submits an unfreeze call for CONF_ERC3643")
    void confidentialSetAddressFrozen_unfreezes() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.CONF_ERC3643);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any()))
                .thenReturn("0x" + "6".repeat(64));
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.confidentialSetAddressFrozen(
                dep.getId(), "0x" + "5".repeat(40), false, UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(txId).isNotNull();
    }

    // ── §16 eWpG Sperrvermerk enforcement ────────────────────────────────────

    @Test
    @DisplayName("subscription mint: one mintAndWhitelist transaction, behind the gates of a mint")
    void mintToSubscriber_admitsAndMintsInOneTransaction() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        String wallet = "0x" + "b".repeat(40);
        org.mockito.ArgumentCaptor<org.web3j.abi.datatypes.Function> call =
                org.mockito.ArgumentCaptor.forClass(org.web3j.abi.datatypes.Function.class);
        when(durableTransactions.submit(eq(dep.getChainConfigId()), eq(WalletRole.TOKEN_AGENT), eq(dep.getContractAddress()), call.capture(), any()))
                .thenReturn("0xhash");

        tokenAdminService.mintToSubscriber(dep.getId(), wallet, java.math.BigInteger.valueOf(800),
                UUID.randomUUID(), "REGISTRY_ADMIN");

        assertThat(call.getValue().getName()).isEqualTo("mintAndWhitelist");
        assertThat(call.getValue().getInputParameters()).extracting(parameter -> String.valueOf(parameter.getValue()))
                .containsExactly(wallet, "800");
        org.mockito.Mockito.verify(destinationGate).require(assetId, wallet, "mint");
        org.mockito.Mockito.verify(durableTransactions).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }

    @Test
    @DisplayName("subscription mint: a blocked wallet and any standard but ERC-20 sign nothing")
    void mintToSubscriber_refusals() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment nft = deploymentFor(assetId, TokenStandard.ERC721);
        String wallet = "0x" + "b".repeat(40);
        assertThatThrownBy(() -> tokenAdminService.mintToSubscriber(nft.getId(), wallet, java.math.BigInteger.ONE,
                UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ERC-20");

        AssetDeployment dep = deploymentFor(UUID.randomUUID(), TokenStandard.ERC20);
        when(holderBlockGate.isBlocked(null, wallet)).thenReturn(true);
        assertThatThrownBy(() -> tokenAdminService.mintToSubscriber(dep.getId(), wallet, java.math.BigInteger.ONE,
                UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(ComplianceGateException.class);
        verifyNoInteractions(durableTransactions);
    }

    @Test
    @DisplayName("mint refuses when the recipient wallet has an active holder block")
    void mint_refusesBlockedRecipientWallet() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        String toAddress = "0x" + "2".repeat(40);
        when(holderBlockGate.isBlocked(null, toAddress)).thenReturn(true);

        assertThatThrownBy(() -> tokenAdminService.mint(
                dep.getId(), toAddress, BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Sperrvermerk");
    }

    @Test
    @DisplayName("forcedTransfer refuses when the destination wallet has an active holder block")
    void forcedTransfer_refusesBlockedDestinationWallet() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        String from = "0x" + "1".repeat(40);
        String to = "0x" + "2".repeat(40);
        when(holderBlockGate.isBlocked(null, from)).thenReturn(false);
        when(holderBlockGate.isBlocked(null, to)).thenReturn(true);

        assertThatThrownBy(() -> tokenAdminService.forcedTransfer(
                dep.getId(), from, to, BigInteger.TEN, "Court order", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Sperrvermerk");
    }

    // ── Review phase 3 (K1): issuer burn + unfreeze under a Sperrvermerk ──────

    @Test
    @DisplayName("regularBurnRefusesBlockedWallet: issuer burn is a §26 Einziehung and honours the Sperrvermerk (T3-01)")
    void regularBurnRefusesBlockedWallet() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        String from = "0x" + "3".repeat(40);
        when(holderBlockGate.isBlocked(null, from)).thenReturn(true);

        assertThatThrownBy(() -> tokenAdminService.regularBurn(
                dep.getId(), from, BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Sperrvermerk");
        verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }

    @Test
    @DisplayName("manualUnfreezeRefusedWhileBlocked: plaintext unfreeze refused under an ACTIVE block (T3-16)")
    void manualUnfreezeRefusedWhileBlocked() {
        String wallet = "0x" + "4".repeat(40);
        when(holderBlockGate.isBlocked(null, wallet)).thenReturn(true);

        assertThatThrownBy(() -> tokenAdminService.unfreezeAddress(
                UUID.randomUUID(), wallet, UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Sperrvermerk");
        verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }

    @Test
    @DisplayName("manualUnfreezeRefusedWhileBlocked: confidential unfreeze refused under an ACTIVE block (T3-16)")
    void confidentialUnfreezeRefusedWhileBlocked() {
        String wallet = "0x" + "5".repeat(40);
        when(holderBlockGate.isBlocked(null, wallet)).thenReturn(true);

        assertThatThrownBy(() -> tokenAdminService.confidentialSetAddressFrozen(
                UUID.randomUUID(), wallet, false, UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Sperrvermerk");
        verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }

    @Test
    @DisplayName("unfreezeAfterBlockLift submits as SYSTEM without consulting the block gate")
    void unfreezeAfterBlockLiftBypassesGate() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        String wallet = "0x" + "6".repeat(40);
        when(durableTransactions.submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any())).thenReturn("0xhash");

        tokenAdminService.unfreezeAfterBlockLift(dep.getId(), wallet);

        verify(durableTransactions).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
        verify(holderBlockGate, never()).isBlocked(any(), any());
    }

    // ── H5: the Sperrvermerk freeze reaches every EVM standard whose contract exposes one ─────────

    private Function submittedFunction() {
        org.mockito.ArgumentCaptor<Function> captor = org.mockito.ArgumentCaptor.forClass(Function.class);
        verify(durableTransactions).submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), captor.capture(), any());
        return captor.getValue();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "freezeAddress reaches the {0} vault (EwpgCompliance.freezeAddress)")
    @org.junit.jupiter.params.provider.EnumSource(value = TokenStandard.class, names = {"ERC4626", "ERC7540"})
    void freezeAddress_reachesVaultTokens(TokenStandard standard) {
        AssetDeployment dep = deploymentFor(UUID.randomUUID(), standard);
        String wallet = "0x" + "7".repeat(40);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any())).thenReturn("0xhash");
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        UUID txId = tokenAdminService.freezeAddress(dep.getId(), wallet, "eWpG §16 Sperrvermerk: order",
                "eWpG §16 Sperrvermerk: order", UUID.randomUUID(), "SYSTEM");

        assertThat(txId).isNotNull();
        Function fn = submittedFunction();
        assertThat(fn.getName()).isEqualTo("freezeAddress");
        assertThat(fn.getInputParameters()).hasSize(2);
        assertThat(fn.getInputParameters().get(0).getValue().toString()).isEqualTo(wallet);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "unfreezeAfterBlockLift reaches the {0} vault")
    @org.junit.jupiter.params.provider.EnumSource(value = TokenStandard.class, names = {"ERC4626", "ERC7540"})
    void unfreezeAfterBlockLift_reachesVaultTokens(TokenStandard standard) {
        AssetDeployment dep = deploymentFor(UUID.randomUUID(), standard);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any())).thenReturn("0xhash");
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        tokenAdminService.unfreezeAfterBlockLift(dep.getId(), "0x" + "7".repeat(40));

        assertThat(submittedFunction().getName()).isEqualTo("unfreezeAddress");
    }

    @Test
    @DisplayName("freezeAddress / unfreezeAfterBlockLift reach a confidential ERC-3643 through blockUser / unblockUser")
    void freezeAddress_reachesConfidentialErc3643() {
        AssetDeployment dep = deploymentFor(UUID.randomUUID(), TokenStandard.CONF_ERC3643);
        String wallet = "0x" + "8".repeat(40);
        when(durableTransactions.submit(any(UUID.class), eq(WalletRole.TOKEN_AGENT), any(), any(Function.class), any())).thenReturn("0xhash");
        when(txService.record(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

        tokenAdminService.freezeAddress(dep.getId(), wallet, "reason", "basis", UUID.randomUUID(), "SYSTEM");
        tokenAdminService.unfreezeAfterBlockLift(dep.getId(), wallet);

        org.mockito.ArgumentCaptor<Function> captor = org.mockito.ArgumentCaptor.forClass(Function.class);
        verify(durableTransactions, org.mockito.Mockito.times(2))
                .submit(any(UUID.class), any(WalletRole.class), any(), captor.capture(), any());
        assertThat(captor.getAllValues()).extracting(Function::getName).containsExactly("blockUser", "unblockUser");
    }

    @Test
    @DisplayName("standards without a freeze on this port are still refused with a pointer to their admin service")
    void freezeAddress_stillRefusesStandardsThatHaveTheirOwnAdminPath() {
        AssetDeployment sft = deploymentFor(UUID.randomUUID(), TokenStandard.ERC3525);
        AssetDeployment spl = deploymentFor(UUID.randomUUID(), TokenStandard.SPL);
        AssetDeployment confidentialErc20 = deploymentFor(UUID.randomUUID(), TokenStandard.CONF_ERC20);
        UUID actor = UUID.randomUUID();

        assertThatThrownBy(() -> tokenAdminService.freezeAddress(sft.getId(), "0x" + "9".repeat(40), "r", "b", actor, "SYSTEM"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Erc3525AdminService");
        assertThatThrownBy(() -> tokenAdminService.freezeAddress(spl.getId(), "0x" + "9".repeat(40), "r", "b", actor, "SYSTEM"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> tokenAdminService.freezeAddress(confidentialErc20.getId(), "0x" + "9".repeat(40), "r", "b", actor, "SYSTEM"))
                .isInstanceOf(UnsupportedOperationException.class);
        verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }

    @Test
    @DisplayName("T3-07: mint / burn / forced operations refused while the register is frozen (TRANSFER_PENDING) or transferred out")
    void mintAndForcedOperationsRefusedWhileRegisterFrozen() {
        for (String status : List.of("TRANSFER_PENDING", "TRANSFERRED_OUT")) {
            UUID assetId = UUID.randomUUID();
            UUID depId = UUID.randomUUID();
            AssetDeployment dep = new AssetDeployment();
            dep.setId(depId);
            dep.setAssetId(assetId);
            dep.setChainConfigId(UUID.randomUUID());
            dep.setChain(Chain.ETHEREUM);
            dep.setNetwork(Network.TESTNET);
            dep.setContractAddress("0x" + "a".repeat(40));
            dep.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
            when(deploymentRepository.findById(depId)).thenReturn(Optional.of(dep));
            when(assetLookupPort.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(
                    assetId, "Test Asset", null, TokenStandard.ERC20, null, null, null, "AST-001", status)));
            String w1 = "0x" + "1".repeat(40);
            String w2 = "0x" + "2".repeat(40);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> tokenAdminService.mint(
                            depId, w1, BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                    .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class)
                    .hasMessageContaining(status);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> tokenAdminService.regularBurn(
                            depId, w1, BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                    .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> tokenAdminService.forcedTransfer(
                            depId, w1, w2, BigInteger.TEN, "Court order", UUID.randomUUID(), "REGISTRY_ADMIN"))
                    .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> tokenAdminService.forceBurn(
                            depId, w1, BigInteger.TEN, "Court order", UUID.randomUUID(), "REGISTRY_ADMIN"))
                    .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class);
            verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
        }
    }

    // ── Phase 4 K6 (P4C-2): outbound destination gate + legalBasis ─────────────

    @Test
    @DisplayName("P4C-2: mint / whitelist / forcedTransfer / forcedApprove are refused when the destination gate refuses; nothing is submitted")
    void destinationGateRefusal_blocksEveryOutboundOperation() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        String unknown = "0x" + "9".repeat(40);
        String other = "0x" + "1".repeat(40);
        org.mockito.Mockito.doThrow(new org.springframework.security.access.AccessDeniedException("not a holder"))
                .when(destinationGate).require(eq(assetId), eq(unknown), any());

        assertThatThrownBy(() -> tokenAdminService.mint(dep.getId(), unknown, BigInteger.TEN, UUID.randomUUID(), "ISSUER"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> tokenAdminService.whitelist(dep.getId(), unknown, UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> tokenAdminService.forcedTransfer(dep.getId(), other, unknown, BigInteger.TEN,
                "Court order 12 O 345/26", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> tokenAdminService.forcedApprove(dep.getId(), other, unknown, BigInteger.TEN,
                "Court order 12 O 345/26", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }

    @Test
    @DisplayName("P4C-2: a forced operation needs a real legalBasis (trimmed >= 10 chars)")
    void forcedOperations_requireRealLegalBasis() {
        UUID assetId = UUID.randomUUID();
        AssetDeployment dep = deploymentFor(assetId, TokenStandard.ERC20);
        assertThatThrownBy(() -> tokenAdminService.forcedTransfer(dep.getId(), "0x" + "1".repeat(40),
                "0x" + "2".repeat(40), BigInteger.TEN, "  n/a  ", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("legalBasis");
        assertThatThrownBy(() -> tokenAdminService.forceBurn(dep.getId(), "0x" + "1".repeat(40),
                BigInteger.TEN, "", UUID.randomUUID(), "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("legalBasis");
        verify(durableTransactions, never()).submit(any(), eq(WalletRole.TOKEN_AGENT), any(), any(), any());
    }
}
