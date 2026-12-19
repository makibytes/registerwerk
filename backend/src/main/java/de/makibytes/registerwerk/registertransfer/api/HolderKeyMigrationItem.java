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
import java.util.UUID;

/** One register entry on one deployment (or a register-only position) of a {@link HolderKeyMigration}. */
@Entity
@Table(name = "holder_key_migration_item")
public class HolderKeyMigrationItem {

    public enum Mode {
        /** The registry submits the forced transfer. */
        TRANSFER,
        /** The operator moves the units with the standard's own tools and records the transaction. */
        MANUAL,
        /** No deployment: the register entry alone changes. */
        REGISTER
    }

    public enum Status {
        PENDING,
        /** ERC-3643: the new wallet's identity registration is on its way. */
        PREPARING,
        SUBMITTED,
        /** The chain shows the units at the new wallet; the register entry has not moved yet. */
        CONFIRMED,
        DONE
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "migration_id", nullable = false)
    private UUID migrationId;

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "holder_id", nullable = false)
    private UUID holderId;

    @Column(name = "successor_holder_id")
    private UUID successorHolderId;

    @Column(name = "deployment_id")
    private UUID deploymentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Mode mode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status = Status.PENDING;

    @Column(precision = 96, scale = 18)
    private BigDecimal amount;

    @Column(name = "freeze_tx_id")
    private UUID freezeTxId;

    @Column(name = "transfer_tx_id")
    private UUID transferTxId;

    @Column(name = "tx_hash")
    private String txHash;

    private String note;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getMigrationId() { return migrationId; }
    public void setMigrationId(UUID migrationId) { this.migrationId = migrationId; }
    public UUID getAssetId() { return assetId; }
    public void setAssetId(UUID assetId) { this.assetId = assetId; }
    public UUID getHolderId() { return holderId; }
    public void setHolderId(UUID holderId) { this.holderId = holderId; }
    public UUID getSuccessorHolderId() { return successorHolderId; }
    public void setSuccessorHolderId(UUID successorHolderId) { this.successorHolderId = successorHolderId; }
    public UUID getDeploymentId() { return deploymentId; }
    public void setDeploymentId(UUID deploymentId) { this.deploymentId = deploymentId; }
    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public UUID getFreezeTxId() { return freezeTxId; }
    public void setFreezeTxId(UUID freezeTxId) { this.freezeTxId = freezeTxId; }
    public UUID getTransferTxId() { return transferTxId; }
    public void setTransferTxId(UUID transferTxId) { this.transferTxId = transferTxId; }
    public String getTxHash() { return txHash; }
    public void setTxHash(String txHash) { this.txHash = txHash; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
}
