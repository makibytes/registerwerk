package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.RpcNode;
import de.makibytes.registerwerk.chain.api.RpcNodeRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the RPC fallback indexer ({@link EvmRpcTransferSyncService}) may serve. The sync and the coverage guard use
 * the same answers, so a deployment the sync skips is never reported as indexed.
 */
@Component
class EvmRpcIndexingPolicy {

    /**
     * Standards whose every balance movement is an ERC-20 {@code Transfer(address,address,uint256)} event: mints,
     * burns and the registry's forced operations included. Other standards use other events, and confidential tokens
     * hide the amounts.
     */
    private static final Set<TokenStandard> OBSERVABLE = EnumSet.of(TokenStandard.ERC20, TokenStandard.ERC3643);

    private static final Pattern ADDRESS = Pattern.compile("0x[0-9a-fA-F]{40}");

    private final boolean enabled;
    private final RpcNodeRepository rpcNodes;
    private final AssetRepository assets;

    EvmRpcIndexingPolicy(@Value("${registerwerk.indexer.evm-rpc.enabled:false}") boolean enabled,
                         RpcNodeRepository rpcNodes, AssetRepository assets) {
        this.enabled = enabled;
        this.rpcNodes = rpcNodes;
        this.assets = assets;
    }

    boolean enabled() {
        return enabled;
    }

    /** An EVM chain that nothing else indexes: no Graph Node and no Chaincache. */
    boolean indexes(ChainConfig chain) {
        return enabled
                && chain.getChainType() == ChainConfig.ChainType.EVM
                && (chain.getGraphNodeUrl() == null || chain.getGraphNodeUrl().isBlank())
                && chain.getFinalitySource() != ChainConfig.FinalitySource.CHAINCACHE
                && rpcNodes.findByChainConfig_IdAndKindAndEnabledTrue(chain.getId(), RpcNode.NodeKind.CHAINCACHE)
                        .isEmpty();
    }

    /** Why the history of {@code deployment} cannot be shown to be complete; empty when it can. */
    Optional<String> gap(AssetDeployment deployment) {
        if (deployment.getDeploymentStatus() != AssetDeployment.DeploymentStatus.CONFIRMED) {
            return Optional.of("the deployment is " + deployment.getDeploymentStatus() + ", not CONFIRMED");
        }
        if (deployment.getContractAddress() == null || !ADDRESS.matcher(deployment.getContractAddress()).matches()) {
            return Optional.of("it has no EVM contract address");
        }
        if (deployment.getBlockNumber() == null) {
            return Optional.of("no creation block is recorded, so its transfer history cannot be read from the start");
        }
        TokenStandard standard = assets.findById(deployment.getAssetId()).map(Asset::getTokenStandard).orElse(null);
        if (standard == null || !OBSERVABLE.contains(standard)) {
            return Optional.of("the RPC indexer reads ERC-20 Transfer events only; " + standard + " is not observable");
        }
        return Optional.empty();
    }
}
