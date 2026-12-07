package de.makibytes.registerwerk.crypto.api;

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

/**
 * One key of the registry. Identity ({@code kid}, purpose, algorithm, public key, where the private key lives) is
 * fixed at registration, and a database trigger enforces it; only {@link #getState()} moves, and the certificate a CA
 * issued for the key can be attached and renewed.
 */
@Entity
@Table(name = "crypto_key")
public class CryptoKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false, length = 128)
    private String kid;

    /** {@link CryptoPurpose#id()}. */
    @Column(nullable = false, updatable = false, length = 40)
    private String purpose;

    /** {@link AlgorithmId#id()}. */
    @Column(nullable = false, updatable = false, length = 40)
    private String algorithm;

    /** SOFTWARE, ENV, PKCS11, AWS_KMS or GCP_KMS: which {@link SigningKeySource} opens the private half. */
    @Column(nullable = false, updatable = false, length = 20)
    private String provider;

    /** Where the private key lives. A reference, never key material. */
    @Column(name = "key_ref", updatable = false, length = 512)
    private String keyRef;

    /** The public key, X.509 SubjectPublicKeyInfo DER. */
    @Column(name = "public_key", nullable = false, updatable = false, columnDefinition = "bytea")
    private byte[] publicKey;

    /** {@code <digest-id>:<hex>} of the SubjectPublicKeyInfo. */
    @Column(nullable = false, updatable = false, length = 100)
    private String fingerprint;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private KeyState state = KeyState.PENDING;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "created_by", updatable = false)
    private UUID createdBy;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "verify_only_at")
    private Instant verifyOnlyAt;

    @Column(name = "compromised_at")
    private Instant compromisedAt;

    @Column(name = "compromise_reason", length = 500)
    private String compromiseReason;

    /** X.509 certificate chain for the public key, PEM, leaf first; for purposes whose signatures name a certificate. */
    @Column(name = "certificate_chain", columnDefinition = "text")
    private String certificateChain;

    @Column(name = "certificate_set_at")
    private Instant certificateSetAt;

    @Version
    private long version;

    protected CryptoKey() {
    }

    public CryptoKey(String kid, CryptoPurpose purpose, AlgorithmId algorithm, String provider, String keyRef,
                     byte[] publicKey, String fingerprint, UUID createdBy) {
        this.kid = kid;
        this.purpose = purpose.id();
        this.algorithm = algorithm.id();
        this.provider = provider;
        this.keyRef = keyRef;
        this.publicKey = publicKey.clone();
        this.fingerprint = fingerprint;
        this.createdBy = createdBy;
    }

    public UUID getId() { return id; }

    public String getKid() { return kid; }

    public CryptoPurpose purpose() {
        return CryptoPurpose.byId(purpose).orElseThrow(() ->
                new IllegalStateException("crypto_key " + kid + " names unknown purpose '" + purpose + "'"));
    }

    public AlgorithmId algorithm() {
        return AlgorithmId.byId(algorithm).orElseThrow(() ->
                new IllegalStateException("crypto_key " + kid + " names unknown algorithm '" + algorithm + "'"));
    }

    public String getPurposeId() { return purpose; }

    public String getAlgorithmId() { return algorithm; }

    public String getProvider() { return provider; }

    public String getKeyRef() { return keyRef; }

    public byte[] getPublicKey() { return publicKey.clone(); }

    public String getFingerprint() { return fingerprint; }

    public KeyState getState() { return state; }

    public Instant getCreatedAt() { return createdAt; }

    public UUID getCreatedBy() { return createdBy; }

    public Instant getActivatedAt() { return activatedAt; }

    public Instant getVerifyOnlyAt() { return verifyOnlyAt; }

    public Instant getCompromisedAt() { return compromisedAt; }

    public String getCompromiseReason() { return compromiseReason; }

    public String getCertificateChain() { return certificateChain; }

    public Instant getCertificateSetAt() { return certificateSetAt; }

    /** Stores the (checked) certificate chain of a PENDING or ACTIVE key; a renewed certificate replaces the old one. */
    public void attachCertificate(String pemChain, Instant at) {
        if (state != KeyState.PENDING && state != KeyState.ACTIVE) {
            throw new IllegalStateException("Key " + kid + " is " + state + "; only a PENDING or ACTIVE key takes a certificate");
        }
        certificateChain = pemChain;
        certificateSetAt = at;
    }

    public void activate(Instant at) {
        if (state != KeyState.PENDING) {
            throw new IllegalStateException("Key " + kid + " is " + state + "; only a PENDING key can be activated");
        }
        state = KeyState.ACTIVE;
        activatedAt = at;
    }

    public void retire(Instant at) {
        if (state != KeyState.ACTIVE) {
            throw new IllegalStateException("Key " + kid + " is " + state + "; only an ACTIVE key can be retired");
        }
        state = KeyState.VERIFY_ONLY;
        verifyOnlyAt = at;
    }

    public void compromise(Instant at, String reason) {
        if (state == KeyState.COMPROMISED) {
            throw new IllegalStateException("Key " + kid + " is already marked compromised");
        }
        state = KeyState.COMPROMISED;
        compromisedAt = at;
        compromiseReason = reason;
    }
}
