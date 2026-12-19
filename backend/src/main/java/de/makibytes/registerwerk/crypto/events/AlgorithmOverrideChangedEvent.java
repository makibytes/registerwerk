package de.makibytes.registerwerk.crypto.events;

import java.util.Map;
import java.util.UUID;

/**
 * A break-glass window was GRANTED or REVOKED. A plain event for the same reason as {@link CryptoKeyChangedEvent}:
 * crypto depends on no other module, so audit turns it into an audit record.
 *
 * @param approverId the validated second approver of the action, if it needed one
 */
public record AlgorithmOverrideChangedEvent(UUID overrideId, String action, UUID actorId, String actorRole,
                                            Map<String, Object> details, UUID approverId) {
}
