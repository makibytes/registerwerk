package de.makibytes.registerwerk.crypto.api;

/** A public key, always checked locally: verification must never depend on the availability of an HSM or a KMS. */
public interface VerifyingKey {

    String kid();

    AlgorithmId algorithm();

    KeyState state();

    boolean verify(byte[] message, byte[] signature);
}
