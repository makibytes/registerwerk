package de.makibytes.registerwerk.chain.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import java.util.Map;
import java.util.UUID;

/** A registry administrator confirmed (or withdrew) that a chain runs the Glamsterdam EVM rules, which
 *  gates contract deployment to it. */
public record ChainAmsterdamSupportChangedEvent(UUID chainConfigId, String identifier, boolean supported,
        UUID actorId, String actorRole) implements AuditableEvent {
    public String eventType()   { return "CHAIN_AMSTERDAM_SUPPORT_CHANGED"; }
    public String subjectType() { return "ChainConfig"; }
    public UUID   subjectId()   { return chainConfigId; }
    public Map<String, Object> payload() {
        return Map.of("identifier", identifier, "supportsAmsterdam", supported);
    }
}
