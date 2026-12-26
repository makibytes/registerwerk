package de.makibytes.registerwerk.asset.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/** A partial redemption settled: each unit of the bond is owed less than before. */
public record BondNominalRepaidEvent(UUID assetId, UUID actorId, String actorRole, UUID corporateActionId,
                                     LocalDate paymentDate, BigDecimal amountPerUnit, BigDecimal outstandingNominal,
                                     int couponsRecalculated) implements AuditableEvent {
    public String eventType()   { return "BOND_NOMINAL_REPAID"; }
    public String subjectType() { return "Asset"; }
    public UUID   subjectId()   { return assetId; }
    public Map<String, Object> payload() {
        return Map.of("corporateActionId", corporateActionId.toString(), "paymentDate", paymentDate.toString(),
                "amountPerUnit", amountPerUnit.toPlainString(),
                "outstandingNominal", outstandingNominal.toPlainString(),
                "couponsRecalculated", couponsRecalculated);
    }
}
