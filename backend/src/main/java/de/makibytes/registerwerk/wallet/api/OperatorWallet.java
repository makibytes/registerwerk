package de.makibytes.registerwerk.wallet.api;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Metadata record for an operator-managed signing wallet.
 *
 * <p>No private-key material is stored here. The actual encrypted keystore lives
 * at {@link #keystorePath} on the backend's docker volume. Decryption uses the
 * master KEK from {@code registerwerk.wallet.master-key} (env-only).
 */
@Entity
@Table(name = "operator_wallet")
@org.hibernate.annotations.SQLRestriction("deleted_at IS NULL")
public class OperatorWallet {

    public enum WalletType {
        EVM, SOLANA, STARKNET, STELLAR, CANTON;

        /** The wallet type that signs on a chain of {@code chainType}. */
        public static WalletType forChain(de.makibytes.registerwerk.chain.api.ChainConfig.ChainType chainType) {
            return switch (chainType) {
                case EVM -> EVM;
                case STARKNET -> STARKNET;
                case STELLAR -> STELLAR;
                case SOLANA -> SOLANA;
                case CANTON -> CANTON;
            };
        }

        /** The chain type whose chains a first wallet of this type becomes the default of. */
        public de.makibytes.registerwerk.chain.api.ChainConfig.ChainType primaryChainType() {
            return de.makibytes.registerwerk.chain.api.ChainConfig.ChainType.valueOf(name());
        }
    }
    public enum CustodyType {
        /** {@code PARTICIPANT}: a Canton party; its Canton participant holds the keys. */
        SOFTWARE, PKCS11, KMS, PARTICIPANT;

        /** Opaque custody: the private key never exists in this process, so it can never be exported. */
        public boolean isOpaque() { return this != SOFTWARE; }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Operator-chosen display name. Must be unique. */
    @Column(nullable = false, unique = true, length = 120)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private WalletType type;

    /** How the wallet is an account on its chain; an EOA until a chain ships smart accounts. */
    @Enumerated(EnumType.STRING)
    @Column(name = "account_model", nullable = false, length = 30)
    private AccountModel accountModel;

    /** Checksummed EVM address (0x…), base58 Solana address, or Canton party ID (Name::fingerprint). */
    @Column(nullable = false, length = 255)
    private String address;

    /** Path to the encrypted keystore file, relative to the configured storage root. */
    @Column(name = "keystore_path", length = 255)
    private String keystorePath;

    /** Selects the opaque signer adapter; existing wallets default to encrypted software storage. */
    @Enumerated(EnumType.STRING)
    @Column(name = "custody_type", nullable = false, length = 20)
    private CustodyType custodyType = CustodyType.SOFTWARE;

    /** PKCS#11 object alias (PKCS11) or cloud-KMS key-version resource name (KMS). Null for software wallets. */
    @Column(name = "key_reference", length = 255)
    private String keyReference;

    /** The chain a smart account is deployed on; null for every other account model. */
    @Column(name = "account_chain_config_id")
    private UUID accountChainConfigId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Column(name = "created_by")
    private UUID createdBy;

    @PreUpdate
    void onUpdate() { this.updatedAt = Instant.now(); }

    @PrePersist
    void onCreate() {
        if (accountModel == null && type != null) {
            accountModel = AccountModel.nativeFor(type);
        }
    }

    // ── Getters & Setters ─────────────────────────────────────────────────────

    public UUID getId() { return id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public WalletType getType() { return type; }
    public void setType(WalletType type) { this.type = type; }

    /** The account model; a wallet that names none is the native account of its type. */
    public AccountModel getAccountModel() {
        return accountModel != null ? accountModel : AccountModel.nativeFor(type);
    }
    public void setAccountModel(AccountModel accountModel) { this.accountModel = accountModel; }

    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }

    public String getKeystorePath() { return keystorePath; }
    public void setKeystorePath(String keystorePath) { this.keystorePath = keystorePath; }

    public CustodyType getCustodyType() { return custodyType; }
    public void setCustodyType(CustodyType custodyType) { this.custodyType = custodyType; }

    public String getKeyReference() { return keyReference; }
    public void setKeyReference(String keyReference) { this.keyReference = keyReference; }

    public UUID getAccountChainConfigId() { return accountChainConfigId; }
    public void setAccountChainConfigId(UUID accountChainConfigId) { this.accountChainConfigId = accountChainConfigId; }

    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public UUID getCreatedBy() { return createdBy; }
    public void setCreatedBy(UUID createdBy) { this.createdBy = createdBy; }
}
