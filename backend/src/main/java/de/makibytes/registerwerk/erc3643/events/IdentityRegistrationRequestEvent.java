package de.makibytes.registerwerk.erc3643.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** One step in the life of an identity registration request: filed, fulfilled, rejected or reopened. */
public record IdentityRegistrationRequestEvent(
        String eventType,
        UUID requestId,
        UUID actorId,
        String actorRole,
        Map<String, Object> details) implements AuditableEvent {

    public static final String REQUESTED = "IDENTITY_REGISTRATION_REQUESTED";
    public static final String FULFILLED = "IDENTITY_REGISTRATION_REQUEST_FULFILLED";
    public static final String REJECTED = "IDENTITY_REGISTRATION_REQUEST_REJECTED";
    public static final String REOPENED = "IDENTITY_REGISTRATION_REQUEST_REOPENED";

    @Override
    public String subjectType() {
        return "IdentityRegistrationRequest";
    }

    @Override
    public UUID subjectId() {
        return requestId;
    }

    @Override
    public Map<String, Object> payload() {
        return details != null ? details : Map.of();
    }
}
