package de.makibytes.registerwerk.registertransfer.api;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * An on-chain movement the registry did not submit, from a wallet that is being migrated or on a chain whose holder
 * signature scheme is declared broken. Somebody with a key moved units; the operator decides what that means.
 */
@Entity
@Table(name = "register_divergence_case")
public class RegisterDivergenceCase {

    public enum DetectionReason { MIGRATING_WALLET, BROKEN_SCHEME }

    public enum Status { OPEN, RESOLVED }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "deployment_id", nullable = false)
    private UUID deploymentId;

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "tx_hash", nullable = false)
    private String txHash;

    @Column(name = "log_index", nullable = false)
    private int logIndex;

    @Column(name = "from_address", nullable = false)
    private String fromAddress;

    @Column(name = "to_address")
    private String toAddress;

    @Column(precision = 96, scale = 18)
    private BigDecimal amount;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "detection_reason", nullable = false, length = 20)
    private DetectionReason detectionReason;

    @Column(name = "migration_id")
    private UUID migrationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status = Status.OPEN;

    @Column(name = "pause_outcome")
    private String pauseOutcome;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt = Instant.now();

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by")
    private UUID resolvedBy;

    private String resolution;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getDeploymentId() { return deploymentId; }
    public void setDeploymentId(UUID deploymentId) { this.deploymentId = deploymentId; }
    public UUID getAssetId() { return assetId; }
    public void setAssetId(UUID assetId) { this.assetId = assetId; }
    public String getTxHash() { return txHash; }
    public void setTxHash(String txHash) { this.txHash = txHash; }
    public int getLogIndex() { return logIndex; }
    public void setLogIndex(int logIndex) { this.logIndex = logIndex; }
    public String getFromAddress() { return fromAddress; }
    public void setFromAddress(String fromAddress) { this.fromAddress = fromAddress; }
    public String getToAddress() { return toAddress; }
    public void setToAddress(String toAddress) { this.toAddress = toAddress; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }
    public DetectionReason getDetectionReason() { return detectionReason; }
    public void setDetectionReason(DetectionReason detectionReason) { this.detectionReason = detectionReason; }
    public UUID getMigrationId() { return migrationId; }
    public void setMigrationId(UUID migrationId) { this.migrationId = migrationId; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getPauseOutcome() { return pauseOutcome; }
    public void setPauseOutcome(String pauseOutcome) { this.pauseOutcome = pauseOutcome; }
    public Instant getOpenedAt() { return openedAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
    public UUID getResolvedBy() { return resolvedBy; }
    public void setResolvedBy(UUID resolvedBy) { this.resolvedBy = resolvedBy; }
    public String getResolution() { return resolution; }
    public void setResolution(String resolution) { this.resolution = resolution; }
}
