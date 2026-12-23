package de.makibytes.registerwerk.corporateactions.web.dto;

import de.makibytes.registerwerk.corporateactions.internal.HeldEntitlementService.HeldEntitlement;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** An unpaid held entitlement; {@code stillBlockedBy} is empty when its payment can be recorded. */
public record HeldEntitlementView(
        UUID entryId, UUID corporateActionId, String actionType, UUID investorId, String investorName,
        String walletAddress, BigDecimal amount, String currency, String heldReason, List<String> stillBlockedBy) {

    public static HeldEntitlementView of(HeldEntitlement held) {
        return new HeldEntitlementView(held.entryId(), held.corporateActionId(), held.actionType().name(),
                held.investorId(), held.investorName(), held.walletAddress(), held.amount(), held.currency(),
                held.heldReason(), held.stillBlockedBy());
    }
}
