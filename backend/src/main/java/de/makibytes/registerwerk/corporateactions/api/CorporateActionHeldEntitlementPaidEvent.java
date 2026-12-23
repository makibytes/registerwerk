package de.makibytes.registerwerk.corporateactions.api;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/** An entitlement that was held back at settlement (blocked holder) has been recorded as paid. */
public record CorporateActionHeldEntitlementPaidEvent(
        UUID corporateActionId, UUID entryId, UUID investorId, String walletAddress, BigDecimal amount,
        String heldReason, String reference, UUID actorId, String actorRole) implements AuditableEvent {
    @Override public String eventType()   { return "CORPORATE_ACTION_HELD_ENTITLEMENT_PAID"; }
    @Override public String subjectType() { return "CORPORATE_ACTION"; }
    @Override public UUID   subjectId()   { return corporateActionId; }
    @Override public Map<String, Object> payload() {
        return Map.of("entryId", String.valueOf(entryId), "investorId", String.valueOf(investorId),
                "walletAddress", String.valueOf(walletAddress), "entitlementAmount", amount.toPlainString(),
                "heldReason", heldReason != null ? heldReason : "", "reference", reference);
    }
}
