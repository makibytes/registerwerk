package de.makibytes.registerwerk.crypto.api;

/**
 * Opens the private half of a registered key. A module that owns a kind of custody (the wallet module's PKCS#11 and
 * KMS clients, the audit module's cloud keys) contributes one; the registry picks the source by the key's provider.
 */
public interface SigningKeySource {

    boolean supports(String provider);

    /** @param keyRef where the key lives (never key material itself); format is the source's own. */
    SigningKey open(String kid, AlgorithmId algorithm, String keyRef);
}
