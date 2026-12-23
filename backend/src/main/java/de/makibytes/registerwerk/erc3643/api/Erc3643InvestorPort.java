package de.makibytes.registerwerk.erc3643.api;

import java.util.UUID;

/**
 * Cross-module surface onto a T-REX suite's identity registry, so the {@code asset} module can tell that a
 * subscriber still has to be registered before units can be minted to them.
 */
public interface Erc3643InvestorPort {

    /**
     * Whether {@code walletAddress} still has to be registered on the deployment's suite. False when the wallet is
     * registered, and when the deployment has no suite (the mint then fails with its own reason).
     */
    boolean awaitsRegistration(UUID deploymentId, String walletAddress);
}
