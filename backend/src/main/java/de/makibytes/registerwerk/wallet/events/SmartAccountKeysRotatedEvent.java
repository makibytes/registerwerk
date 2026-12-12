package de.makibytes.registerwerk.wallet.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** A registry smart account now requires other keys; its address and roles are unchanged. */
public record SmartAccountKeysRotatedEvent(
        UUID walletId, String accountAddress, String txHash, String ecdsaSigner, String pqPublicKey,
        UUID actorId, String actorRole, UUID dualControlApproverId) implements AuditableEvent {
    public String eventType()   { return "SMART_ACCOUNT_KEYS_ROTATED"; }
    public String subjectType() { return "OperatorWallet"; }
    public UUID   subjectId()   { return walletId; }
    public Map<String, Object> payload() {
        return Map.of("account", accountAddress, "txHash", txHash, "ecdsaSigner", ecdsaSigner,
                "pqPublicKey", pqPublicKey);
    }
    public UUID   dualControlApproverId() { return dualControlApproverId; }
}
