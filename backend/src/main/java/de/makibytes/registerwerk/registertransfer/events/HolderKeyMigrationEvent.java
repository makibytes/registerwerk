package de.makibytes.registerwerk.registertransfer.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** A step of a holder's move to a new wallet. */
public record HolderKeyMigrationEvent(UUID migrationId, Action action, UUID actorId, String actorRole,
                                      Map<String, Object> details, UUID approverId) implements AuditableEvent {

    public enum Action {
        REQUESTED, IDENTITY_VERIFIED, FROZEN, APPROVED, TRANSFER_SUBMITTED, TRANSFER_RECORDED, ENTRY_MOVED,
        COMPLETED, REJECTED, CANCELLED
    }

    @Override public String eventType() { return "HOLDER_KEY_MIGRATION_" + action.name(); }
    @Override public String subjectType() { return "HolderKeyMigration"; }
    @Override public UUID subjectId() { return migrationId; }
    @Override public Map<String, Object> payload() { return details; }
    @Override public UUID dualControlApproverId() { return approverId; }
}
