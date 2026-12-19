package de.makibytes.registerwerk.wallet.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A step of a registry smart account's recovery: its recovery key set or removed, a replacement of its signers
 * proposed, executed or refused, or (without an actor) one found on chain by the watch.
 */
public record SmartAccountRecoveryEvent(
        UUID walletId, String accountAddress, String action, String txHash, Map<String, Object> details,
        UUID actorId, String actorRole, UUID dualControlApproverId) implements AuditableEvent {
    public String eventType()   { return "SMART_ACCOUNT_RECOVERY_" + action; }
    public String subjectType() { return "OperatorWallet"; }
    public UUID   subjectId()   { return walletId; }
    public Map<String, Object> payload() {
        Map<String, Object> payload = new HashMap<>(details);
        payload.put("account", accountAddress);
        if (txHash != null) {
            payload.put("txHash", txHash);
        }
        return payload;
    }
    public UUID   dualControlApproverId() { return dualControlApproverId; }
}
