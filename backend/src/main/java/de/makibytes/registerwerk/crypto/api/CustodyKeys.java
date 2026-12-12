package de.makibytes.registerwerk.crypto.api;

import java.util.Optional;

/**
 * Keys that already exist in a custody the crypto module is configured for (a PKCS#11 token, a cloud KMS), for modules
 * that sign with their own keys and not with a key of the registry: the wallet module's Ed25519 wallets. Nothing is
 * registered and no key is made; the private half stays where it is.
 */
public interface CustodyKeys {

    /** Providers a key reference can name here: {@code PKCS11}, {@code GCP_KMS}, {@code AWS_KMS}. */
    String PKCS11 = "PKCS11";
    String GCP_KMS = "GCP_KMS";
    String AWS_KMS = "AWS_KMS";

    /** The provider a cloud-KMS key reference belongs to: a Cloud KMS key version name, otherwise AWS KMS. */
    static String kmsProviderOf(String keyRef) {
        return keyRef != null && keyRef.startsWith("projects/") ? GCP_KMS : AWS_KMS;
    }

    /** Whether a custody for {@code provider} is configured on this instance. */
    boolean available(String provider);

    /**
     * The public key (SubjectPublicKeyInfo) the custody reports for the key, which a cloud KMS can do; empty when the
     * custody cannot report it (a PKCS#11 token: the caller supplies the public key).
     *
     * @throws IllegalArgumentException if the key is not an {@code algorithm} key or cannot be read
     */
    Optional<byte[]> publicKey(String provider, AlgorithmId algorithm, String keyRef);

    /**
     * Opens the key for signing; its {@link SigningKey#kid()} is the key reference.
     *
     * @throws IllegalStateException if no custody for {@code provider} is configured
     */
    SigningKey open(String provider, AlgorithmId algorithm, String keyRef);
}
