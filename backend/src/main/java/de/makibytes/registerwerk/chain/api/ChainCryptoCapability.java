package de.makibytes.registerwerk.chain.api;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One (account model, signature scheme) pair on one chain, and what Registerwerk may do with it there. The account
 * model is the name of {@code wallet.api.AccountModel} (the wallet module depends on this one, so it is text here) and
 * the scheme an algorithm id of the crypto registry.
 */
@Entity
@Table(name = "chain_crypto_capability")
public class ChainCryptoCapability {

    /** What the operator and the backend can do with the pair. */
    public enum Status {
        /** The backend has an adapter and the operator allows it: wallets can be made defaults of the chain with it. */
        ACTIVE,
        /** Scheduled: the chain ships it or an adapter is being built. Named so the screens can show what is coming. */
        PLANNED,
        /** Conceivable once the chain supports it; nothing is scheduled. */
        POSSIBLE,
        /** The operator switched it off, whether or not an adapter exists. */
        DISABLED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "chain_config_id", nullable = false, updatable = false)
    private UUID chainConfigId;

    @Column(name = "account_model", nullable = false, updatable = false, length = 30)
    private String accountModel;

    /** {@code AlgorithmId#id()}. */
    @Column(nullable = false, updatable = false, length = 40)
    private String scheme;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(name = "account_class_hash", length = 80)
    private String accountClassHash;

    @Column(length = 500)
    private String note;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected ChainCryptoCapability() {
    }

    public ChainCryptoCapability(UUID chainConfigId, String accountModel, String scheme, Status status,
                                 String accountClassHash, String note) {
        this.chainConfigId = chainConfigId;
        this.accountModel = accountModel;
        this.scheme = scheme;
        this.status = status;
        this.accountClassHash = accountClassHash;
        this.note = note;
    }

    public void update(Status status, String accountClassHash, String note, UUID by) {
        this.status = status;
        this.accountClassHash = accountClassHash;
        this.note = note;
        this.updatedBy = by;
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getChainConfigId() { return chainConfigId; }
    public String getAccountModel() { return accountModel; }
    public String getScheme() { return scheme; }
    public Status getStatus() { return status; }
    public String getAccountClassHash() { return accountClassHash; }
    public String getNote() { return note; }
    public UUID getUpdatedBy() { return updatedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
