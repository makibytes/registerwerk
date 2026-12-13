package de.makibytes.registerwerk.registertransfer.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** A register divergence case was opened or resolved. */
public record RegisterDivergenceEvent(UUID caseId, boolean resolved, UUID actorId, String actorRole,
                                      Map<String, Object> details) implements AuditableEvent {

    @Override public String eventType() { return resolved ? "REGISTER_DIVERGENCE_RESOLVED" : "REGISTER_DIVERGENCE_OPENED"; }
    @Override public String subjectType() { return "RegisterDivergenceCase"; }
    @Override public UUID subjectId() { return caseId; }
    @Override public Map<String, Object> payload() { return details; }
}
