package de.makibytes.registerwerk.trading.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** The chain shows the payment back with the buyer; nothing was delivered. */
public record TradeDvpReturnedEvent(UUID executionId, String tradeId)
        implements AuditableEvent {
    public String eventType()   { return "TRADE_DVP_PAYMENT_RETURNED"; }
    public String subjectType() { return "TradeExecution"; }
    public UUID   subjectId()   { return executionId; }
    public UUID   actorId()     { return null; }
    public String actorRole()   { return "SYSTEM"; }
    public Map<String, Object> payload() { return Map.of("tradeId", tradeId); }
}
