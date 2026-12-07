package de.makibytes.registerwerk.crypto.api;

import java.util.List;
import java.util.UUID;

/** Life of the keys in the registry. Callers are responsible for step-up and the second approver. */
public interface CryptoKeyAdmin {

    List<CryptoKey> list();

    /**
     * Records a public key and where its private half lives; the key is PENDING until activated. With
     * {@code publicKeySpki} null, the public key is read from the custody where the provider can report it (a cloud
     * KMS); for any other provider it is required.
     */
    CryptoKey register(String kid, CryptoPurpose purpose, AlgorithmId algorithm, String provider, String keyRef,
                       byte[] publicKeySpki, UUID actorId, String actorRole);

    /**
     * Makes a PENDING key the one that signs, after its private half has signed a challenge the registered public key
     * verifies. The previously active key becomes verify-only.
     */
    CryptoKey activate(String kid, UUID actorId, String actorRole, UUID approverId);

    /**
     * Marks a key whose private half may be known. Its signatures keep verifying but stop counting as evidence.
     *
     * <p>If the key was active and {@code replacementKid} is null, nothing signs for that purpose and algorithm until
     * another key is activated. {@code replacementKid} names a PENDING key of the same purpose and algorithm that is
     * activated in the same transaction instead; it is mandatory where the audit trail signs with the key
     * ({@link CryptoPurpose#auditTrailSignsWithIt()}), because the record of the compromise needs a signing key.
     */
    CryptoKey markCompromised(String kid, String reason, String replacementKid, UUID actorId, String actorRole,
                              UUID approverId);

    /**
     * A PKCS#10 certificate signing request (PEM) for the key's public key under {@code subject} (an X.500 name),
     * signed by the key's private half, for the CA that is to certify it. The key must be PENDING or ACTIVE; a PENDING
     * key signs nothing but its own proofs (this request and the activation challenge).
     */
    String certificateRequest(String kid, String subject, UUID actorId, String actorRole);

    /**
     * Attaches the certificate chain (PEM, leaf first) a CA issued for the key, after checking that the leaf names the
     * key's public key, that each certificate is issued by the next and that the leaf is valid now (for
     * {@link CryptoPurpose#DOCUMENT_SIGNATURE} also that it fits PDF signatures). A renewed certificate replaces the
     * previous one.
     */
    CryptoKey attachCertificate(String kid, String pemChain, UUID actorId, String actorRole, UUID approverId);
}
