package de.makibytes.registerwerk.crypto.api;

/** A private key that can sign, wherever it lives (software, HSM, cloud KMS). */
public interface SigningKey {

    String kid();

    AlgorithmId algorithm();

    /** Signs the message as given; domain separation has already been applied by the caller. */
    byte[] sign(byte[] message);
}
