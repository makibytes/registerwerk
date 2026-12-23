package de.makibytes.registerwerk.asset.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/** The reference rate of one floating-rate coupon period was recorded, which fixes its amount. */
public record CouponRateFixedEvent(UUID assetId, UUID couponPaymentId, int periodNo, String referenceRate,
                                   BigDecimal value, LocalDate fixingDate, BigDecimal amountPerUnit,
                                   UUID actorId, String actorRole) implements AuditableEvent {
    @Override public String eventType()   { return "COUPON_RATE_FIXED"; }
    @Override public String subjectType() { return "Asset"; }
    @Override public UUID   subjectId()   { return assetId; }
    @Override public Map<String, Object> payload() {
        return Map.of("couponPaymentId", String.valueOf(couponPaymentId), "periodNo", periodNo,
                "referenceRate", referenceRate, "value", value.toPlainString(),
                "fixingDate", fixingDate.toString(), "amountPerUnit", amountPerUnit.toPlainString());
    }
}
