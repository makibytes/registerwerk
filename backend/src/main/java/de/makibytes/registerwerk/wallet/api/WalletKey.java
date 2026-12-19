package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * One key of an operator wallet: its algorithm, where its private key lives and what it is for. An account can have
 * several (a primary key, a recovery key a chain adds later, the signers of a smart account), each with its own
 * algorithm, so a wallet is no longer "one ECDSA key".
 *
 * <p>The primary key mirrors what the wallet itself records about its custody. The other keys are recorded beside
 * it; they take no part in signing until a chain's account model uses them.
 */
@Entity
@Table(name = "wallet_key")
public class WalletKey {

    public enum Role { PRIMARY, RECOVERY, COSIGNER }

    public enum State { ACTIVE, RETIRED, COMPROMISED }

    /** Where the private key lives; {@code EXTERNAL} is held elsewhere and only recorded here. */
    public enum Custody {
        SOFTWARE, PKCS11, KMS, PARTICIPANT, EXTERNAL;

        public static Custody of(OperatorWallet.CustodyType type) {
            return valueOf(type.name());
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "wallet_id", nullable = false)
    private UUID walletId;

    /** The {@link AlgorithmId#id()} of the signature scheme. */
    @Column(name = "key_type", nullable = false, length = 40)
    private String keyType;

    @Enumerated(EnumType.STRING)
    @Column(name = "custody_type", nullable = false, length = 20)
    private Custody custody;

    @Column(name = "key_ref", length = 255)
    private String keyRef;

    @Column(name = "public_key")
    private byte[] publicKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private State state = State.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "retired_at")
    private Instant retiredAt;

    public UUID getId() { return id; }

    public UUID getWalletId() { return walletId; }
    public void setWalletId(UUID walletId) { this.walletId = walletId; }

    public String getKeyType() { return keyType; }
    public void setKeyType(String keyType) { this.keyType = keyType; }

    /** The algorithm, or {@code null} when the stored id is one this build does not know. */
    public AlgorithmId algorithm() {
        return AlgorithmId.byId(keyType).orElse(null);
    }

    public Custody getCustody() { return custody; }
    public void setCustody(Custody custody) { this.custody = custody; }

    public String getKeyRef() { return keyRef; }
    public void setKeyRef(String keyRef) { this.keyRef = keyRef; }

    public byte[] getPublicKey() { return publicKey; }
    public void setPublicKey(byte[] publicKey) { this.publicKey = publicKey; }

    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }

    public State getState() { return state; }

    public Instant getCreatedAt() { return createdAt; }

    public UUID getCreatedBy() { return createdBy; }
    public void setCreatedBy(UUID createdBy) { this.createdBy = createdBy; }

    public Instant getRetiredAt() { return retiredAt; }

    /** Takes the key out of service; a compromised key is never a candidate again. */
    public void retire(State newState, Instant when) {
        if (newState == State.ACTIVE) {
            throw new IllegalArgumentException("A key is retired into RETIRED or COMPROMISED");
        }
        if (state == State.COMPROMISED && newState == State.RETIRED) {
            throw new IllegalStateException("A compromised key stays compromised");
        }
        this.state = newState;
        if (retiredAt == null) {
            this.retiredAt = when;
        }
    }
}
