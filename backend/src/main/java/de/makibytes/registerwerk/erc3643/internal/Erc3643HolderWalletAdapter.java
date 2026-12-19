package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.erc3643.api.Erc3643HolderWalletPort;
import de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistryRepository;
import de.makibytes.registerwerk.erc3643.api.Erc3643Suite;
import de.makibytes.registerwerk.erc3643.api.Erc3643SuiteRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;

/** {@link Erc3643HolderWalletPort} on the suite lifecycle and identity registry services. */
@Component
@Transactional
class Erc3643HolderWalletAdapter implements Erc3643HolderWalletPort {

    private final Erc3643SuiteRepository suites;
    private final Erc3643IdentityRegistryRepository registry;
    private final IdentityRegistryService identities;
    private final Erc3643LifecycleService lifecycle;
    private final AssetDeploymentRepository deployments;

    Erc3643HolderWalletAdapter(Erc3643SuiteRepository suites, Erc3643IdentityRegistryRepository registry,
                               IdentityRegistryService identities, Erc3643LifecycleService lifecycle,
                               AssetDeploymentRepository deployments) {
        this.suites = suites;
        this.registry = registry;
        this.identities = identities;
        this.lifecycle = lifecycle;
        this.deployments = deployments;
    }

    @Override
    public boolean ensureRegistered(UUID deploymentId, String wallet, UUID legalEntityId, UUID actorId,
                                    String actorRole) {
        Erc3643Suite suite = suite(deploymentId);
        if (identities.isRegistered(suite.getId(), wallet)) {
            return identities.isVerified(suite.getId(), wallet);
        }
        AssetDeployment deployment = deployments.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
        identities.registerInvestor(suite.getId(), wallet, legalEntityId, deployment.getChainConfigId(), null,
                actorId, actorRole);
        return false;
    }

    @Override
    public UUID forcedTransfer(UUID deploymentId, String from, String to, BigDecimal amount, String reason,
                               UUID actorId, String actorRole) {
        return lifecycle.forcedTransfer(suite(deploymentId).getId(), from, to, amount, reason, actorId, actorRole);
    }

    @Override
    public UUID freeze(UUID deploymentId, String wallet, UUID actorId, String actorRole) {
        return lifecycle.freezeAddress(suite(deploymentId).getId(), wallet, actorId, actorRole);
    }

    @Override
    public void deregister(UUID deploymentId, String wallet, UUID actorId, String actorRole) {
        Erc3643Suite suite = suite(deploymentId);
        registry.findBySuiteIdAndWalletAddressAndRemovedAtIsNull(suite.getId(), wallet.toLowerCase(Locale.ROOT))
                .ifPresent(entry -> identities.removeInvestor(suite.getId(), entry.getId(), actorId, actorRole));
    }

    @Override
    public UUID pause(UUID deploymentId, UUID actorId, String actorRole) {
        return lifecycle.pause(suite(deploymentId).getId(), actorId, actorRole);
    }

    private Erc3643Suite suite(UUID deploymentId) {
        return suites.findByAssetDeploymentId(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("Erc3643Suite", deploymentId));
    }
}
