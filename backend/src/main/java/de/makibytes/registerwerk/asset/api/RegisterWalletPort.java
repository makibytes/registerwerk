package de.makibytes.registerwerk.asset.api;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The register side of a holder's move to a new wallet. The register entry keeps its identity; a temporary entry with
 * nominal 0 lets the chain move to the new wallet first (the destination gate and the holder sync need the wallet to be
 * registered), and the original entry takes the new address once the units are there.
 */
public interface RegisterWalletPort {

    /** @return the temporary entry for the new wallet */
    UUID openSuccessorEntry(UUID assetId, UUID investorId, String newWallet, UUID actorId, String actorRole,
                            UUID correlationId);

    /**
     * Gives the entry {@code holderId} the wallet {@code newWallet}.
     *
     * @param successorHolderId the temporary entry to close, or null when the position exists in the register only
     * @param nominalAmount     the units the chain shows at the new wallet, or null to keep the entry's amount
     * @param reference         the recorded instruction, naming the migration
     */
    void changeWallet(UUID holderId, UUID successorHolderId, String newWallet, BigDecimal nominalAmount,
                      String reference, UUID approverId, UUID actorId, String actorRole, UUID correlationId);

    /** Closes the temporary entry of an abandoned migration. */
    void closeSuccessorEntry(UUID assetId, UUID successorHolderId, UUID actorId, String actorRole);
}
