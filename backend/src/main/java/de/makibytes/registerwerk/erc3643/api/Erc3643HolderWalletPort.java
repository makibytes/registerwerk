package de.makibytes.registerwerk.erc3643.api;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The agent operations a holder's move to a new wallet needs on an ERC-3643 (T-REX) suite, addressed by deployment:
 * register the new wallet for the holder's ONCHAINID, force the transfer, drop the old wallet.
 */
public interface Erc3643HolderWalletPort {

    /**
     * Registers {@code wallet} in the suite's identity registry for the entity, unless it already is.
     *
     * @return true when the wallet is registered and verified, so a transfer to it would pass; false while the
     *         registration is still on its way
     */
    boolean ensureRegistered(UUID deploymentId, String wallet, UUID legalEntityId, UUID actorId, String actorRole);

    UUID forcedTransfer(UUID deploymentId, String from, String to, BigDecimal amount, String reason,
                        UUID actorId, String actorRole);

    UUID freeze(UUID deploymentId, String wallet, UUID actorId, String actorRole);

    /** Removes the wallet from the suite's identity registry, if it is in it: it can no longer receive units. */
    void deregister(UUID deploymentId, String wallet, UUID actorId, String actorRole);

    UUID pause(UUID deploymentId, UUID actorId, String actorRole);
}
