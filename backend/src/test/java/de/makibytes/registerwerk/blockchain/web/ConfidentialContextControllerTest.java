package de.makibytes.registerwerk.blockchain.web;

import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("ConfidentialContextController — the chain a browser must encrypt and decrypt on")
class ConfidentialContextControllerTest {

    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final AssetLookupPort assets = mock(AssetLookupPort.class);
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final ConfidentialContextController controller =
            new ConfidentialContextController(deployments, assets, chains);

    private final UUID assetId = UUID.randomUUID();
    private final UUID deploymentId = UUID.randomUUID();

    private AssetDeployment givenDeployment() {
        AssetDeployment dep = new AssetDeployment();
        dep.setId(deploymentId);
        dep.setAssetId(assetId);
        dep.setChain(Chain.ETHEREUM);
        dep.setNetwork(Network.TESTNET);
        dep.setContractAddress("0x" + "a".repeat(40));
        when(deployments.findByIdAndAssetId(deploymentId, assetId)).thenReturn(Optional.of(dep));
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(
                assetId, "Confidential Asset", null, TokenStandard.CONF_ERC20, null, null, null, "AST-1", null)));
        return dep;
    }

    private static ChainConfig row(String identifier, ChainConfig.NetworkType type, long chainId, boolean enabled) {
        ChainConfig config = new ChainConfig();
        config.setIdentifier(identifier);
        config.setNetworkType(type);
        config.setChainId(chainId);
        config.setEnabled(enabled);
        return config;
    }

    @Test
    @DisplayName("resolves a seeded testnet row, whose identifier is not '<CHAIN>_TESTNET'")
    void resolvesSeededTestnetRow() {
        givenDeployment();
        when(chains.findByIdentifierStartingWith("ETHEREUM_")).thenReturn(List.of(
                row("ETHEREUM_MAINNET", ChainConfig.NetworkType.MAINNET, 1L, true),
                row("ETHEREUM_SEPOLIA", ChainConfig.NetworkType.TESTNET, 11155111L, true)));

        assertThat(controller.context(assetId, deploymentId).getBody().chainId()).isEqualTo(11155111L);
    }

    @Test
    @DisplayName("the chain recorded on the deployment wins")
    void usesRecordedChainConfig() {
        UUID recorded = UUID.randomUUID();
        givenDeployment().setChainConfigId(recorded);
        when(chains.findById(recorded)).thenReturn(Optional.of(
                row("ETHEREUM_HOODI", ChainConfig.NetworkType.TESTNET, 560048L, true)));

        assertThat(controller.context(assetId, deploymentId).getBody().chainId()).isEqualTo(560048L);
    }

    @Test
    @DisplayName("refuses to guess between two enabled testnets")
    void refusesAmbiguousChain() {
        givenDeployment();
        when(chains.findByIdentifierStartingWith("ETHEREUM_")).thenReturn(List.of(
                row("ETHEREUM_SEPOLIA", ChainConfig.NetworkType.TESTNET, 11155111L, true),
                row("ETHEREUM_HOODI", ChainConfig.NetworkType.TESTNET, 560048L, true)));

        assertThatThrownBy(() -> controller.context(assetId, deploymentId))
                .isInstanceOf(IllegalStateException.class);
    }
}
