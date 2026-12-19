package de.makibytes.registerwerk.registertransfer.api;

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
import java.util.List;
import java.util.UUID;

/**
 * A holder's move from a wallet whose key can no longer be trusted to a new one. The holder is proven by an identity
 * check, never by the old key; two operators approve; the register entries keep their identity and attributes and only
 * their wallet address changes, once the chain has moved.
 */
@Entity
@Table(name = "holder_key_migration")
public class HolderKeyMigration {

    public enum Status { REQUESTED, VERIFIED, IN_PROGRESS, COMPLETED, REJECTED, CANCELLED }

    /** How the holder showed control of the new wallet. */
    public enum NewWalletProof { SIGNATURE, NONE }

    /** The identity check behind a migration. Signatures made with a broken algorithm are no evidence. */
    public enum IdentityMethod { IN_PERSON, VIDEO_IDENTIFICATION, NOTARISED_DECLARATION, CALLBACK_TO_KNOWN_CONTACT, OTHER }

    public static final List<Status> OPEN = List.of(Status.REQUESTED, Status.VERIFIED, Status.IN_PROGRESS);

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "legal_entity_id", nullable = false)
    private UUID legalEntityId;

    @Column(name = "old_wallet_address", nullable = false)
    private String oldWalletAddress;

    @Column(name = "new_wallet_address", nullable = false)
    private String newWalletAddress;

    @Column(nullable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status = Status.REQUESTED;

    @Enumerated(EnumType.STRING)
    @Column(name = "new_wallet_proof", nullable = false, length = 10)
    private NewWalletProof newWalletProof = NewWalletProof.NONE;

    @Column(name = "requested_by")
    private UUID requestedBy;

    @Column(name = "requested_by_role")
    private String requestedByRole;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt = Instant.now();

    @Enumerated(EnumType.STRING)
    @Column(name = "identity_method", length = 30)
    private IdentityMethod identityMethod;

    @Column(name = "identity_evidence")
    private String identityEvidence;

    @Column(name = "identity_verified_by")
    private UUID identityVerifiedBy;

    @Column(name = "identity_verified_at")
    private Instant identityVerifiedAt;

    @Column(name = "approved_by")
    private UUID approvedBy;

    @Column(name = "second_approver_id")
    private UUID secondApproverId;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "closed_reason")
    private String closedReason;

    @Version
    private long version;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getLegalEntityId() { return legalEntityId; }
    public void setLegalEntityId(UUID legalEntityId) { this.legalEntityId = legalEntityId; }
    public String getOldWalletAddress() { return oldWalletAddress; }
    public void setOldWalletAddress(String oldWalletAddress) { this.oldWalletAddress = oldWalletAddress; }
    public String getNewWalletAddress() { return newWalletAddress; }
    public void setNewWalletAddress(String newWalletAddress) { this.newWalletAddress = newWalletAddress; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public NewWalletProof getNewWalletProof() { return newWalletProof; }
    public void setNewWalletProof(NewWalletProof newWalletProof) { this.newWalletProof = newWalletProof; }
    public UUID getRequestedBy() { return requestedBy; }
    public void setRequestedBy(UUID requestedBy) { this.requestedBy = requestedBy; }
    public String getRequestedByRole() { return requestedByRole; }
    public void setRequestedByRole(String requestedByRole) { this.requestedByRole = requestedByRole; }
    public Instant getRequestedAt() { return requestedAt; }
    public void setRequestedAt(Instant requestedAt) { this.requestedAt = requestedAt; }
    public IdentityMethod getIdentityMethod() { return identityMethod; }
    public void setIdentityMethod(IdentityMethod identityMethod) { this.identityMethod = identityMethod; }
    public String getIdentityEvidence() { return identityEvidence; }
    public void setIdentityEvidence(String identityEvidence) { this.identityEvidence = identityEvidence; }
    public UUID getIdentityVerifiedBy() { return identityVerifiedBy; }
    public void setIdentityVerifiedBy(UUID identityVerifiedBy) { this.identityVerifiedBy = identityVerifiedBy; }
    public Instant getIdentityVerifiedAt() { return identityVerifiedAt; }
    public void setIdentityVerifiedAt(Instant identityVerifiedAt) { this.identityVerifiedAt = identityVerifiedAt; }
    public UUID getApprovedBy() { return approvedBy; }
    public void setApprovedBy(UUID approvedBy) { this.approvedBy = approvedBy; }
    public UUID getSecondApproverId() { return secondApproverId; }
    public void setSecondApproverId(UUID secondApproverId) { this.secondApproverId = secondApproverId; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant approvedAt) { this.approvedAt = approvedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
    public String getClosedReason() { return closedReason; }
    public void setClosedReason(String closedReason) { this.closedReason = closedReason; }
}
