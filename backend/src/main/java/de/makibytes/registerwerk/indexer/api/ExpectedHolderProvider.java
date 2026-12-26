package de.makibytes.registerwerk.indexer.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Says who a wallet belongs to when the register itself has no entry for it yet but knows why units arrived there,
 * such as a purchase that was settled on chain. Without this the holder sync has to refuse the whole asset: a
 * transfer alone never says who the holder is.
 */
public interface ExpectedHolderProvider {

    /** @param walletAddress lower case */
    Optional<UUID> investorFor(UUID assetId, String walletAddress);
}
