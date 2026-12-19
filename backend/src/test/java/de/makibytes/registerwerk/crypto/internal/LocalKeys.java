package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

/** Key pairs and signatures made locally, standing in for what a KMS does with its own keys in the tests. */
final class LocalKeys {

    static final Provider BC = new BouncyCastleProvider();

    private LocalKeys() {
    }

    static KeyPair generate(AlgorithmId algorithm) throws GeneralSecurityException {
        return switch (algorithm) {
            case ED25519 -> KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            case ECDSA_P256, ECDSA_P384 -> {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
                generator.initialize(new ECGenParameterSpec(algorithm == AlgorithmId.ECDSA_P256 ? "secp256r1" : "secp384r1"));
                yield generator.generateKeyPair();
            }
            case ML_DSA_44, ML_DSA_65, ML_DSA_87, SLH_DSA_SHA2_128S ->
                    KeyPairGenerator.getInstance(algorithm.jcaName(), BC).generateKeyPair();
            default -> throw new IllegalArgumentException(algorithm.id());
        };
    }

    /** The pure signature of {@code message}. */
    static byte[] sign(AlgorithmId algorithm, PrivateKey key, byte[] message) throws GeneralSecurityException {
        Signature signature = switch (algorithm) {
            case ED25519, ECDSA_P256, ECDSA_P384 -> Signature.getInstance(algorithm.jcaName());
            default -> Signature.getInstance(algorithm.jcaName(), BC);
        };
        signature.initSign(key);
        signature.update(message);
        return signature.sign();
    }

    /** ECDSA over a digest made elsewhere, DER-encoded. */
    static byte[] signDigest(PrivateKey key, byte[] digest) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("NONEwithECDSA");
        signature.initSign(key);
        signature.update(digest);
        return signature.sign();
    }

    /** ML-DSA from the message representative μ, the way a KMS signs "external μ". */
    static byte[] signMu(PrivateKey key, byte[] mu) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("ML-DSA-EXTERNAL-MU", BC);
        signature.initSign(key);
        signature.update(mu);
        return signature.sign();
    }

    /** Bouncy Castle's own computation of μ, to check ours against. */
    static byte[] calculateMu(PrivateKey key, byte[] message) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("ML-DSA-CALCULATE-MU", BC);
        signature.initSign(key);
        signature.update(message);
        return signature.sign();
    }
}
