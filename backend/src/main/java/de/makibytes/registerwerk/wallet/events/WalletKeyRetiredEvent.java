package de.makibytes.registerwerk.wallet.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import java.util.Map;
import java.util.UUID;

/** A recorded wallet key left service, as retired or as compromised. */
public record WalletKeyRetiredEvent(
        UUID walletId, UUID keyId, String keyType, String state,
        UUID actorId, String actorRole, UUID dualControlApproverId) implements AuditableEvent {
    public String eventType()   { return "WALLET_KEY_RETIRED"; }
    public String subjectType() { return "OperatorWallet"; }
    public UUID   subjectId()   { return walletId; }
    public Map<String, Object> payload() {
        return Map.of("keyId", keyId.toString(), "keyType", keyType, "state", state);
    }
    public UUID   dualControlApproverId() { return dualControlApproverId; }
}
