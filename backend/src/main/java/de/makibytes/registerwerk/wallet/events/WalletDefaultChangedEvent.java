package de.makibytes.registerwerk.wallet.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A wallet became the default of one or more roles on a chain. */
public record WalletDefaultChangedEvent(
        UUID walletId, UUID actorId, String actorRole, UUID chainConfigId, List<WalletRole> roles,
        UUID dualControlApproverId)
        implements AuditableEvent {
    public String eventType()   { return "WALLET_DEFAULT_CHANGED"; }
    public String subjectType() { return "OperatorWallet"; }
    public UUID   subjectId()   { return walletId; }
    public Map<String, Object> payload() {
        if (chainConfigId == null) {
            return Map.of();
        }
        List<String> names = roles == null ? List.of() : roles.stream().map(Enum::name).toList();
        return Map.of("chainConfigId", chainConfigId.toString(), "roles", names);
    }
    public UUID   dualControlApproverId() { return dualControlApproverId; }
}
