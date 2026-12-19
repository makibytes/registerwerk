package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Resolves the participant and instrument of a Canton operation and serializes submissions per chain.
 *
 * <p>New instruments are administered by the chain's default Canton wallet party. An existing instrument is
 * administered by the party in its address, whatever the current default wallet is.
 */
@Component
class CantonLedgerAccess {

    private final BlockchainClientRegistry registry;
    private final ChainConfigRepository chains;
    private final AssetDeploymentRepository deployments;
    private final WalletSigner wallets;
    private final ChainSubmissionExecutor submissions;

    CantonLedgerAccess(BlockchainClientRegistry registry, ChainConfigRepository chains,
                       AssetDeploymentRepository deployments, WalletSigner wallets,
                       ChainSubmissionExecutor submissions) {
        this.registry = registry;
        this.chains = chains;
        this.deployments = deployments;
        this.wallets = wallets;
        this.submissions = submissions;
    }

    /** For creating an instrument. */
    record NewInstrument(CantonLedgerClient client, String registryParty) {}

    /** For operating on a deployed instrument. */
    record Deployed(CantonLedgerClient client, AssetDeployment deployment, CantonInstrument instrument) {

        /** The instrument's single active rules contract. */
        String rulesContractId() {
            return exactlyOne(client.activeContracts(instrument.admin(), CantonRegistryModel.INSTRUMENT_RULES)
                    .stream()
                    .filter(c -> CantonRegistryModel.isInstrument(
                            c.arguments().getFieldsMap().get("instrumentId"), instrument))
                    .toList(), "instrument rules for " + instrument.address()).contractId();
        }
    }

    static <T> T exactlyOne(List<T> matches, String what) {
        if (matches.size() != 1) {
            throw new InvalidStateTransitionException(
                    "The ledger holds " + matches.size() + " active " + what + "; expected exactly one");
        }
        return matches.getFirst();
    }

    <T> CompletableFuture<T> onNewInstrument(Network network, Function<NewInstrument, T> operation) {
        List<ChainConfig> matches = chains.findByEnabledTrue().stream()
                .filter(c -> c.getChainType() == ChainConfig.ChainType.CANTON)
                .filter(c -> c.getNetworkType().name().equals(network.name()))
                .toList();
        if (matches.size() != 1) {
            throw new InvalidStateTransitionException(
                    "Expected one enabled Canton chain for " + network + ", found " + matches.size());
        }
        ChainConfig chain = matches.getFirst();
        return CompletableFuture.supplyAsync(() -> submissions.execute(chain.getId(), () -> operation.apply(
                new NewInstrument(client(chain), wallets.cantonPartyForChain(chain.getId(), WalletRole.DEPLOYER)))));
    }

    <T> CompletableFuture<T> onDeployment(UUID deploymentId, Function<Deployed, T> operation) {
        ChainConfig chain = chainOf(load(deploymentId));
        // Reloaded inside the serialized submission, after any submission queued before this one.
        return CompletableFuture.supplyAsync(() -> submissions.execute(chain.getId(),
                () -> operation.apply(deployed(chain, load(deploymentId)))));
    }

    /** A read of a deployed instrument, outside the submission queue. */
    Deployed read(UUID deploymentId) {
        AssetDeployment deployment = load(deploymentId);
        return deployed(chainOf(deployment), deployment);
    }

    private Deployed deployed(ChainConfig chain, AssetDeployment deployment) {
        if (deployment.getDeploymentStatus() != AssetDeployment.DeploymentStatus.CONFIRMED) {
            throw new InvalidStateTransitionException(
                    "The Canton deployment " + deployment.getId() + " is not confirmed");
        }
        CantonInstrument instrument = CantonInstrument.parse(deployment.getContractAddress());
        if (!instrument.id().equals(deployment.getAssetId().toString())) {
            throw new IllegalStateException("Instrument " + instrument.address() + " is not the one of asset "
                    + deployment.getAssetId());
        }
        return new Deployed(client(chain), deployment, instrument);
    }

    private AssetDeployment load(UUID deploymentId) {
        return deployments.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
    }

    private ChainConfig chainOf(AssetDeployment deployment) {
        return DeploymentChainConfig.resolve(chains, deployment)
                .filter(ChainConfig::isEnabled)
                .filter(c -> c.getChainType() == ChainConfig.ChainType.CANTON)
                .orElseThrow(() -> new InvalidStateTransitionException(
                        "No enabled Canton chain for deployment " + deployment.getId()));
    }

    private CantonLedgerClient client(ChainConfig chain) {
        return registry.getCantonClientByIdentifier(chain.getIdentifier());
    }
}
