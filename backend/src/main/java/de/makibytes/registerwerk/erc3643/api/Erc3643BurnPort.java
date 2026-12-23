package de.makibytes.registerwerk.erc3643.api;

import java.math.BigInteger;
import java.util.UUID;

/**
 * Cross-module surface onto the T-REX agent burn, so the {@code asset} module can retire the units of a redeemed
 * ERC-3643 token without importing {@code erc3643.internal}.
 */
public interface Erc3643BurnPort {

    /** Whether the deployment has a T-REX suite with a deployed token the register can burn on. */
    boolean canBurn(UUID deploymentId);

    /**
     * Burns {@code amount} whole units held by {@code from}. Refuses a blocked wallet and a frozen register.
     *
     * @return a blockchain-transaction tracking UUID
     * @throws de.makibytes.registerwerk.shared.EntityNotFoundException if the deployment has no suite
     */
    UUID burn(UUID deploymentId, String from, BigInteger amount, String legalBasis, UUID actorId, String actorRole);
}
