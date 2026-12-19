package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.chain.api.Network;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Registry operations on a Canton instrument: issuance and the corrections of the register (§§ 24, 26 eWpG).
 * Holder-initiated transfers go through the CIP-0056 transfer and allocation factories with the holder's own
 * authority, not through Registerwerk.
 *
 * <p>Futures carry the Ledger API update id (the counterpart of a transaction hash). Every method takes the
 * acting operator's {@code actorId}/{@code actorRole} for the audit event.
 */
public interface CantonTokenOperations {

    /**
     * A holding of a deployed instrument.
     *
     * @param frozen frozen by the registry
     * @param locked reserved by a pending transfer or allocation
     */
    record HoldingView(String contractId, String owner, BigDecimal amount, boolean frozen, boolean locked) {}

    /** Creates the instrument's registry rules; the result's contract address is the instrument address. */
    CompletableFuture<TokenDeploymentResult> createInstrument(
            UUID assetId, Network network, String issuerPartyId, UUID actorId, String actorRole);

    /** Issues units to a party and records it as eligible to receive transfers of the instrument. */
    CompletableFuture<String> issue(
            UUID deploymentId, String recipientPartyId, BigDecimal amount, UUID actorId, String actorRole);

    /** Moves units of one holding to another party without the owner's consent (§ 24 eWpG). */
    CompletableFuture<String> forceTransfer(
            UUID deploymentId, String holdingContractId,
            String toParty, BigDecimal amount, String reason, UUID actorId, String actorRole);

    CompletableFuture<String> freezeHolding(UUID deploymentId, String holdingContractId, UUID actorId, String actorRole);

    CompletableFuture<String> unfreezeHolding(UUID deploymentId, String holdingContractId, UUID actorId, String actorRole);

    /** Cancels units of one holding (§ 26 eWpG). */
    CompletableFuture<String> burn(UUID deploymentId, String holdingContractId, BigDecimal amount, String reason,
                                   UUID actorId, String actorRole);

    /** Stops holder-initiated transfers and allocations; registry operations keep working. */
    CompletableFuture<String> pauseInstrument(UUID deploymentId, UUID actorId, String actorRole);

    CompletableFuture<String> unpauseInstrument(UUID deploymentId, UUID actorId, String actorRole);

    /** The instrument's active holdings, read from the ledger. */
    List<HoldingView> holdings(UUID deploymentId);
}
