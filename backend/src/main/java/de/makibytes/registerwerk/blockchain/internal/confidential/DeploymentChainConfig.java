package de.makibytes.registerwerk.blockchain.internal.confidential;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;

import java.util.List;
import java.util.Optional;

/**
 * The {@code chain_config} row a deployment lives on: the one recorded on the deployment, otherwise the only
 * enabled row of its chain and network type. Identifiers name the concrete network (ETHEREUM_SEPOLIA,
 * POLYGON_AMOY), so they cannot be derived as {@code <chain>_<network>}.
 */
public final class DeploymentChainConfig {

    private DeploymentChainConfig() {
    }

    /** Empty when the row is missing or more than one row qualifies; never a guess. */
    public static Optional<ChainConfig> resolve(ChainConfigRepository chains, AssetDeployment deployment) {
        if (deployment.getChainConfigId() != null) {
            return chains.findById(deployment.getChainConfigId());
        }
        List<ChainConfig> matches = chains
                .findByIdentifierStartingWith(deployment.getChain().name() + "_").stream()
                .filter(ChainConfig::isEnabled)
                .filter(config -> config.getNetworkType().name().equals(deployment.getNetwork().name()))
                .toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }
}
