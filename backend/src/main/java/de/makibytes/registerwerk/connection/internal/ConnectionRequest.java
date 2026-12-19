package de.makibytes.registerwerk.connection.internal;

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

/** An issuer's request to do business with an investor, and what became of it. */
@Entity
@Table(name = "connection_request")
public class ConnectionRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "requester_entity_id", nullable = false, updatable = false)
    private UUID requesterEntityId;

    @Column(name = "target_entity_id", nullable = false, updatable = false)
    private UUID targetEntityId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private ConnectionStatus status = ConnectionStatus.REQUESTED;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt = Instant.now();

    @Column(name = "requested_by", nullable = false, updatable = false)
    private UUID requestedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    /** The side that took the last decision; a cool-down applies only when it was the investor. */
    @Column(name = "decided_by_entity_id")
    private UUID decidedByEntityId;

    @Version
    private long version;

    protected ConnectionRequest() {
    }

    ConnectionRequest(UUID requesterEntityId, UUID targetEntityId, UUID requestedBy) {
        this.requesterEntityId = requesterEntityId;
        this.targetEntityId = targetEntityId;
        this.requestedBy = requestedBy;
    }

    void decide(ConnectionStatus newStatus, UUID userId, UUID entityId) {
        this.status = newStatus;
        this.decidedAt = Instant.now();
        this.decidedBy = userId;
        this.decidedByEntityId = entityId;
    }

    public UUID getId() { return id; }
    public UUID getRequesterEntityId() { return requesterEntityId; }
    public UUID getTargetEntityId() { return targetEntityId; }
    public ConnectionStatus getStatus() { return status; }
    public Instant getRequestedAt() { return requestedAt; }
    public UUID getRequestedBy() { return requestedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public UUID getDecidedBy() { return decidedBy; }
    public UUID getDecidedByEntityId() { return decidedByEntityId; }
}
