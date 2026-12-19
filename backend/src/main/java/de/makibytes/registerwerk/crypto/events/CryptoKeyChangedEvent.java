package de.makibytes.registerwerk.crypto.events;

import java.util.Map;
import java.util.UUID;

/**
 * A key of the registry changed: REGISTERED, ACTIVATED, RETIRED or COMPROMISED. Carries the key id, purpose, algorithm and
 * fingerprint, never key material. A plain event on purpose: the crypto module depends on no other module, so the audit
 * module (which depends on crypto) turns it into an audit record.
 *
 * @param approverId the validated second approver of the action, if it needed one
 */
public record CryptoKeyChangedEvent(UUID keyId, String action, UUID actorId, String actorRole,
                                    Map<String, Object> details, UUID approverId) {
}
