package de.makibytes.registerwerk.crypto.api;

import java.util.List;
import java.util.UUID;

/**
 * Key pairs made inside a custody that can make them (a PKCS#11 token): the private half never exists outside it. The
 * new key is registered PENDING; activating it is the separate, dual-controlled step of {@link CryptoKeyAdmin}. Callers
 * are responsible for step-up.
 */
public interface CryptoKeyGeneration {

    /** Providers that can generate here, for example {@code PKCS11}, whether or not they are enabled. */
    List<String> providers();

    /**
     * Generates a key pair in {@code provider} and registers its public key.
     *
     * @param kid the key id, also the token object's label; blank = derived from purpose, algorithm and a random part
     */
    CryptoKey generate(String kid, CryptoPurpose purpose, AlgorithmId algorithm, String provider, UUID actorId,
                       String actorRole);

    /** What the custody is and which signature algorithms it implements, as the token itself reports them. */
    CustodyStatus status(String provider);

    record CustodyStatus(String provider, boolean enabled, String token, String manufacturer, String model,
                         List<AlgorithmSupport> algorithms, String error) { }

    record AlgorithmSupport(String algorithm, String keyGenMechanism, String signMechanism, boolean supported) { }
}
