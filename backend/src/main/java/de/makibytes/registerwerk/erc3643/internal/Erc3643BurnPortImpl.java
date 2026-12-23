package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.erc3643.api.Erc3643BurnPort;
import de.makibytes.registerwerk.erc3643.api.Erc3643Suite;
import de.makibytes.registerwerk.erc3643.api.Erc3643SuiteRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;

@Component
class Erc3643BurnPortImpl implements Erc3643BurnPort {

    private final Erc3643SuiteRepository suiteRepository;
    private final Erc3643LifecycleService lifecycleService;

    Erc3643BurnPortImpl(Erc3643SuiteRepository suiteRepository, Erc3643LifecycleService lifecycleService) {
        this.suiteRepository = suiteRepository;
        this.lifecycleService = lifecycleService;
    }

    @Override
    public boolean canBurn(UUID deploymentId) {
        return suiteRepository.findByAssetDeploymentId(deploymentId)
                .map(Erc3643Suite::getTokenAddress)
                .filter(token -> !token.isBlank() && !token.startsWith("0x-PENDING"))
                .isPresent();
    }

    @Override
    public UUID burn(UUID deploymentId, String from, BigInteger amount, String legalBasis, UUID actorId,
            String actorRole) {
        Erc3643Suite suite = suiteRepository.findByAssetDeploymentId(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("Erc3643Suite", deploymentId));
        return lifecycleService.forceBurn(suite.getId(), from, new BigDecimal(amount), legalBasis, actorId, actorRole);
    }
}
