package de.makibytes.registerwerk.wallet.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import java.util.Map;
import java.util.UUID;

/** A key was recorded for a wallet: its algorithm, custody and role, never key material. */
public record WalletKeyRegisteredEvent(
        UUID walletId, UUID keyId, String keyType, String custody, String role,
        UUID actorId, String actorRole, UUID dualControlApproverId) implements AuditableEvent {
    public String eventType()   { return "WALLET_KEY_REGISTERED"; }
    public String subjectType() { return "OperatorWallet"; }
    public UUID   subjectId()   { return walletId; }
    public Map<String, Object> payload() {
        return Map.of("keyId", keyId.toString(), "keyType", keyType, "custody", custody, "role", role);
    }
    public UUID   dualControlApproverId() { return dualControlApproverId; }
}
