package de.makibytes.registerwerk.trading.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** The chain shows the buyer's payment held by the DvP contract: the seller can deliver. */
public record TradeDvpPaymentLockedEvent(UUID executionId, String tradeId, UUID buyerEntityId, UUID sellerEntityId)
        implements AuditableEvent {
    public String eventType()   { return "TRADE_DVP_PAYMENT_LOCKED"; }
    public String subjectType() { return "TradeExecution"; }
    public UUID   subjectId()   { return executionId; }
    public UUID   actorId()     { return null; }
    public String actorRole()   { return "SYSTEM"; }
    public Map<String, Object> payload() { return Map.of("tradeId", tradeId); }
}
