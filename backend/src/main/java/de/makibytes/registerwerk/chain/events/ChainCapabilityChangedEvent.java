package de.makibytes.registerwerk.chain.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** An operator changed what a chain's account model and signature scheme may be used for. */
public record ChainCapabilityChangedEvent(UUID capabilityId, UUID chainConfigId, String chainIdentifier,
                                          String accountModel, String scheme, String fromStatus, String toStatus,
                                          boolean accountClassHashChanged, UUID actorId, String actorRole)
        implements AuditableEvent {

    @Override public String eventType()   { return "CHAIN_CAPABILITY_CHANGED"; }
    @Override public String subjectType() { return "ChainCryptoCapability"; }
    @Override public UUID   subjectId()   { return capabilityId; }

    @Override
    public Map<String, Object> payload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chain", chainIdentifier);
        payload.put("accountModel", accountModel);
        payload.put("scheme", scheme);
        payload.put("fromStatus", fromStatus);
        payload.put("toStatus", toStatus);
        payload.put("accountClassHashChanged", accountClassHashChanged);
        return payload;
    }
}
