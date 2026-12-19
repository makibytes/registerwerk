package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.VerifyingKey;

import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;

/** Verifies with a public key held in memory; no HSM or KMS round trip. */
final class SoftwareVerifyingKey implements VerifyingKey {

    private final String kid;
    private final AlgorithmId algorithm;
    private final KeyState state;
    private final PublicKey publicKey;

    SoftwareVerifyingKey(String kid, AlgorithmId algorithm, KeyState state, byte[] spki) throws GeneralSecurityException {
        this.kid = kid;
        this.algorithm = algorithm;
        this.state = state;
        this.publicKey = Jca.publicKey(algorithm, spki);
    }

    @Override
    public String kid() { return kid; }

    @Override
    public AlgorithmId algorithm() { return algorithm; }

    @Override
    public KeyState state() { return state; }

    @Override
    public boolean verify(byte[] message, byte[] signature) {
        try {
            Signature verifier = Jca.signature(algorithm);
            verifier.initVerify(publicKey);
            verifier.update(message);
            return verifier.verify(signature);
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }
}
