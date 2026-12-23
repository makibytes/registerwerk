package de.makibytes.registerwerk.erc3643.api;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/** A company's request to have one of its wallets entered in a deployment's identity registry. */
@Entity
@Table(name = "identity_registration_request")
public class IdentityRegistrationRequest {

    public enum Status { OPEN, REGISTERED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "entity_id", nullable = false, updatable = false)
    private UUID entityId;

    @Column(name = "asset_id", nullable = false, updatable = false)
    private UUID assetId;

    @Column(name = "deployment_id", nullable = false, updatable = false)
    private UUID deploymentId;

    /** Lower-case, as the identity registry mirror stores it. */
    @Column(name = "wallet_address", nullable = false, updatable = false, length = 66)
    private String walletAddress;

    @Column(updatable = false, length = 1000)
    private String note;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status = Status.OPEN;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt = Instant.now();

    @Column(name = "requested_by", nullable = false, updatable = false)
    private UUID requestedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decision_reason", length = 1000)
    private String decisionReason;

    @Version
    private long version;

    protected IdentityRegistrationRequest() {}

    public IdentityRegistrationRequest(UUID entityId, UUID assetId, UUID deploymentId,
                                       String walletAddress, String note, UUID requestedBy) {
        this.entityId = entityId;
        this.assetId = assetId;
        this.deploymentId = deploymentId;
        this.walletAddress = walletAddress;
        this.note = note;
        this.requestedBy = requestedBy;
    }

    public void decide(Status outcome, UUID actorId, String reason) {
        this.status = outcome;
        this.decidedAt = Instant.now();
        this.decidedBy = actorId;
        this.decisionReason = reason;
    }

    /** Back to the operator's queue: the registration that answered it did not happen on chain. */
    public void reopen() {
        this.status = Status.OPEN;
        this.decidedAt = null;
        this.decidedBy = null;
        this.decisionReason = null;
    }

    public UUID getId() { return id; }
    public UUID getEntityId() { return entityId; }
    public UUID getAssetId() { return assetId; }
    public UUID getDeploymentId() { return deploymentId; }
    public String getWalletAddress() { return walletAddress; }
    public String getNote() { return note; }
    public Status getStatus() { return status; }
    public Instant getRequestedAt() { return requestedAt; }
    public UUID getRequestedBy() { return requestedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public UUID getDecidedBy() { return decidedBy; }
    public String getDecisionReason() { return decisionReason; }
}
