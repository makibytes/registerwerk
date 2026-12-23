package de.makibytes.registerwerk.asset.events;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * A holder whose redemption payment had been held back has now been paid. When the asset's redemption has already run,
 * the units that payment retires still have to be burned. Audited by the publisher's own event.
 */
public record HeldRedemptionPaidEvent(UUID assetId, String walletAddress, BigDecimal nominalAtRecord, UUID actorId,
                                      String actorRole) {
}
