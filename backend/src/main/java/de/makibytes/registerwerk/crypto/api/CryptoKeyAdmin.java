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
}
