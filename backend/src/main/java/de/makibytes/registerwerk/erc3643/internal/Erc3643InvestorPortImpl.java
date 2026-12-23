package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistryRepository;
import de.makibytes.registerwerk.erc3643.api.Erc3643InvestorPort;
import de.makibytes.registerwerk.erc3643.api.Erc3643SuiteRepository;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.UUID;

@Component
class Erc3643InvestorPortImpl implements Erc3643InvestorPort {

    private final Erc3643SuiteRepository suiteRepository;
    private final Erc3643IdentityRegistryRepository identityRegistry;

    Erc3643InvestorPortImpl(Erc3643SuiteRepository suiteRepository,
            Erc3643IdentityRegistryRepository identityRegistry) {
        this.suiteRepository = suiteRepository;
        this.identityRegistry = identityRegistry;
    }

    @Override
    public boolean awaitsRegistration(UUID deploymentId, String walletAddress) {
        return suiteRepository.findByAssetDeploymentId(deploymentId)
                .map(suite -> !identityRegistry.existsBySuiteIdAndWalletAddressAndRemovedAtIsNull(
                        suite.getId(), walletAddress.toLowerCase(Locale.ROOT)))
                .orElse(false);
    }
}
