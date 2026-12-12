package de.makibytes.registerwerk.crypto.api;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One break-glass window for an algorithm declared BROKEN: who opened it, why, with whom, and until when. */
@Entity
@Table(name = "crypto_algorithm_override")
public class AlgorithmOverride {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** {@link AlgorithmId#id()}. */
    @Column(nullable = false, updatable = false, length = 40)
    private String algorithm;

    @Column(nullable = false, updatable = false, length = 500)
    private String reason;

    @Column(name = "granted_by", nullable = false, updatable = false)
    private UUID grantedBy;

    @Column(name = "approved_by", updatable = false)
    private UUID approvedBy;

    @Column(name = "granted_at", nullable = false, updatable = false)
    private Instant grantedAt = Instant.now();

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoked_by")
    private UUID revokedBy;

    protected AlgorithmOverride() {
    }

    public AlgorithmOverride(AlgorithmId algorithm, String reason, UUID grantedBy, UUID approvedBy, Instant expiresAt) {
        this.algorithm = algorithm.id();
        this.reason = reason;
        this.grantedBy = grantedBy;
        this.approvedBy = approvedBy;
        this.expiresAt = expiresAt;
    }

    public boolean isOpenAt(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public void revoke(UUID by, Instant now) {
        this.revokedAt = now;
        this.revokedBy = by;
    }

    public UUID getId() { return id; }
    public String getAlgorithm() { return algorithm; }
    public String getReason() { return reason; }
    public UUID getGrantedBy() { return grantedBy; }
    public UUID getApprovedBy() { return approvedBy; }
    public Instant getGrantedAt() { return grantedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRevokedAt() { return revokedAt; }
    public UUID getRevokedBy() { return revokedBy; }
}
