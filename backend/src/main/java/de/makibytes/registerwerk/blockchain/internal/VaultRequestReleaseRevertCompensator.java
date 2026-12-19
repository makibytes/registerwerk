package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.deployment.api.VaultRequest;
import de.makibytes.registerwerk.deployment.api.VaultRequestRepository;
import de.makibytes.registerwerk.deployment.api.VaultRequestStatus;
import de.makibytes.registerwerk.finality.api.BlockIdentity;
import de.makibytes.registerwerk.finality.api.ChainEffectCompensator;
import de.makibytes.registerwerk.finality.api.ChainEffectRecord;
import de.makibytes.registerwerk.finality.api.CompensationCategory;
import de.makibytes.registerwerk.finality.api.CompensationOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Undoes a forced release of a claimable ERC-7540 position whose block was retracted: the request goes
 * back to {@code FULFILLED} (claimable), so the registry can submit the release again. The fulfilment's
 * own block identity is kept separately and is not touched.
 */
@Component
class VaultRequestReleaseRevertCompensator implements ChainEffectCompensator {

    static final String EFFECT_TYPE = "VAULT_REQUEST_RELEASED";

    private static final Logger log = LoggerFactory.getLogger(VaultRequestReleaseRevertCompensator.class);

    private final VaultRequestRepository vaultRequestRepository;

    VaultRequestReleaseRevertCompensator(VaultRequestRepository vaultRequestRepository) {
        this.vaultRequestRepository = vaultRequestRepository;
    }

    @Override
    public String effectType() { return EFFECT_TYPE; }

    @Override
    public CompensationCategory category() { return CompensationCategory.INVERSE_FLIP; }

    @Override
    public CompensationOutcome compensate(ChainEffectRecord effect) {
        UUID id = effect.entityId();
        VaultRequest request = vaultRequestRepository.findById(id).orElse(null);
        if (request == null) {
            return new CompensationOutcome.NotApplicable("VaultRequest " + id + " no longer exists");
        }
        if (request.getRequestStatus() != VaultRequestStatus.FORCE_RELEASED
                || !effect.chainConfigId().equals(request.getChainConfigId())
                || !BlockIdentity.sameIncarnation(request.getReleaseBlockNumber(), request.getReleaseBlockHash(),
                        effect.blockNumber(), effect.blockHash())
                || !BlockIdentity.sameHash(effect.txHash(), request.getReleaseTx())) {
            return new CompensationOutcome.NotApplicable(
                    "VaultRequest " + id + " does not reflect this release occurrence");
        }
        log.error("VaultRequest id={} was marked FORCE_RELEASED but the release's block was retracted by a reorg "
                + "— the release never happened on-chain; reverting to FULFILLED (claimable).", id);
        request.setRequestStatus(VaultRequestStatus.FULFILLED);
        request.setReleaseTx(null);
        request.setReleaseBlockNumber(null);
        request.setReleaseBlockHash(null);
        request.setForcedToAddr(null);
        request.setLegalBasis(null);
        vaultRequestRepository.save(request);
        return new CompensationOutcome.Compensated("Reverted VaultRequest " + id + " to FULFILLED after retraction");
    }
}
