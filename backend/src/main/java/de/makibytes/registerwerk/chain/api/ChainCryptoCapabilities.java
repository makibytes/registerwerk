package de.makibytes.registerwerk.chain.api;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The chain crypto capability registry: per chain, which account models and signature schemes can be used and in what
 * state. It is data, so a chain that ships a new scheme is a configuration change and an adapter, not a new code path
 * in every caller. Callers are responsible for step-up.
 */
public interface ChainCryptoCapabilities {

    List<ChainCryptoCapability> list();

    List<ChainCryptoCapability> forChain(UUID chainConfigId);

    /** Adds the pairs a chain of this type is known to have and that are not recorded yet. Never changes a recorded one. */
    void ensureDefaults(ChainConfig chain);

    /**
     * @throws de.makibytes.registerwerk.shared.InvalidStateTransitionException unless the pair is ACTIVE on the chain
     */
    void requireActive(UUID chainConfigId, String accountModel, AlgorithmId scheme);

    /** The account class hash recorded for the account model on the chain, if one is. */
    Optional<String> accountClassHash(UUID chainConfigId, String accountModel);

    /** True if the backend has an adapter for the pair on a chain of this type: only such a pair can be ACTIVE. */
    boolean implemented(ChainConfig.ChainType chainType, String accountModel, AlgorithmId scheme);

    ChainCryptoCapability update(UUID id, ChainCryptoCapability.Status status, String accountClassHash, String note,
                                 UUID actorId, String actorRole);
}
