package de.makibytes.registerwerk.chain.web.dto;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;

import java.time.Instant;
import java.util.UUID;

/**
 * A capability with what the crypto policy says about its scheme. {@code blocked} means the scheme is BROKEN and no
 * break-glass window is open, so the registry refuses to sign with it on this chain; {@code overridden} means it is
 * BROKEN but a window is open.
 */
public record ChainCapabilityResponse(
        UUID id,
        UUID chainConfigId,
        String chainIdentifier,
        String chainDisplayName,
        String chainType,
        String accountModel,
        String scheme,
        boolean quantumResistant,
        String status,
        /** What the crypto policy says about the scheme; null when the id is not in the registry. */
        String schemeState,
        boolean implemented,
        boolean blocked,
        boolean overridden,
        String accountClassHash,
        String note,
        Instant updatedAt) {

    public static ChainCapabilityResponse of(ChainCryptoCapability capability, ChainConfig chain, AlgorithmState state,
                                             boolean implemented, boolean windowOpen) {
        AlgorithmId algorithm = AlgorithmId.byId(capability.getScheme()).orElse(null);
        boolean broken = state == AlgorithmState.BROKEN;
        // A Canton participant holds its parties' keys: nothing here signs, so the emergency switch has nothing to block.
        boolean live = capability.getStatus() == ChainCryptoCapability.Status.ACTIVE
                && !"CANTON_PARTY".equals(capability.getAccountModel());
        return new ChainCapabilityResponse(capability.getId(), chain.getId(), chain.getIdentifier(),
                chain.getDisplayName(), chain.getChainType().name(), capability.getAccountModel(), capability.getScheme(),
                algorithm != null && algorithm.quantumResistant(), capability.getStatus().name(),
                state == null ? null : state.name(), implemented, live && broken && !windowOpen,
                live && broken && windowOpen, capability.getAccountClassHash(), capability.getNote(),
                capability.getUpdatedAt());
    }
}
