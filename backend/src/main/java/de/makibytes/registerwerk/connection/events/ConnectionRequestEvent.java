package de.makibytes.registerwerk.connection.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** Every transition of a connection request; {@code action} is the status it arrived in. */
public record ConnectionRequestEvent(UUID connectionId, String action, UUID actorId, String actorRole,
                                     Map<String, Object> details) implements AuditableEvent {

    public String eventType()   { return "CONNECTION_" + action; }
    public String subjectType() { return "ConnectionRequest"; }
    public UUID   subjectId()   { return connectionId; }
    public Map<String, Object> payload() { return details != null ? details : Map.of(); }
}
