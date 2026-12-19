package de.makibytes.registerwerk.blockchain.events;

import de.makibytes.registerwerk.audit.api.AuditableEvent;

import java.util.Map;
import java.util.UUID;

/** Fired when an operator submits the deployment of a Starknet signer account. */
public record StarknetAccountDeploymentSubmittedEvent(
        UUID chainConfigId, UUID actorId, String actorRole, Map<String, Object> details,
        UUID dualControlApproverId) implements AuditableEvent {

    public String eventType()   { return "STARKNET_ACCOUNT_DEPLOYMENT_SUBMITTED"; }
    public String subjectType() { return "ChainConfig"; }
    public UUID   subjectId()   { return chainConfigId; }
    public Map<String, Object> payload() { return details != null ? details : Map.of(); }
}
