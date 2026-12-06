package de.makibytes.registerwerk.crypto.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Audit record for the life of a key in the registry: REGISTERED, ACTIVATED, RETIRED, COMPROMISED. Carries the key id,
 * purpose, algorithm and fingerprint, never key material.
 */
public record CryptoKeyChangedEvent(UUID keyId, String action, UUID actorId, String actorRole,
                                    Map<String, Object> details, UUID approverId) implements AuditableEvent {

    @Override
    public String eventType() { return "CRYPTO_KEY_" + action; }

    @Override
    public String subjectType() { return "CryptoKey"; }

    @Override
    public UUID subjectId() { return keyId; }

    @Override
    public Map<String, Object> payload() {
        return new LinkedHashMap<>(details);
    }

    @Override
    public UUID dualControlApproverId() { return approverId; }
}
