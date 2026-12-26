package de.makibytes.registerwerk.asset.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Writes a settled partial redemption onto the bond. Asked by {@code corporateactions}, which settles it. */
public interface BondRepayments {

    /**
     * Lowers what one unit is still owed and recomputes the coupons that follow. Saying it again for the same
     * corporate action changes nothing.
     *
     * @param paymentDate the coupon date the repayment was due on; that day's coupon keeps the old nominal
     */
    void repay(UUID assetId, LocalDate paymentDate, BigDecimal amountPerUnit, UUID corporateActionId,
               UUID actorId, String actorRole);
}
