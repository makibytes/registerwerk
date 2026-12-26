package de.makibytes.registerwerk.trading.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** What the chain shows for this trade does not match the agreed terms. */
public record TradeDvpMismatchEvent(UUID executionId, String tradeId, String problem)
        implements AuditableEvent {
    public String eventType()   { return "TRADE_DVP_TERMS_MISMATCH"; }
    public String subjectType() { return "TradeExecution"; }
    public UUID   subjectId()   { return executionId; }
    public UUID   actorId()     { return null; }
    public String actorRole()   { return "SYSTEM"; }
    public Map<String, Object> payload() { return Map.of("tradeId", tradeId, "problem", problem); }
}
