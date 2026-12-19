package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;

/**
 * The only place that calls {@code Signature.getInstance} / {@code KeyFactory.getInstance} for the signature
 * algorithms. Bouncy Castle is used as an explicit provider instance and never registered globally, so adding it does
 * not change which implementation any other code gets.
 */
final class Jca {

    private static final Provider BC = new BouncyCastleProvider();

    private Jca() {
    }

    static Signature signature(AlgorithmId algorithm) throws GeneralSecurityException {
        requireSoftware(algorithm);
        return "BC".equals(algorithm.jcaProvider())
                ? Signature.getInstance(algorithm.jcaName(), BC)
                : Signature.getInstance(algorithm.jcaName());
    }

    static PublicKey publicKey(AlgorithmId algorithm, byte[] spki) throws GeneralSecurityException {
        requireSoftware(algorithm);
        String keyFactory = switch (algorithm) {
            case ECDSA_P256, ECDSA_P384 -> "EC";
            case RSA_PKCS1_SHA256 -> "RSA";
            default -> algorithm.jcaName();
        };
        KeyFactory factory = "BC".equals(algorithm.jcaProvider())
                ? KeyFactory.getInstance(keyFactory, BC)
                : KeyFactory.getInstance(keyFactory);
        return factory.generatePublic(new X509EncodedKeySpec(spki));
    }

    private static void requireSoftware(AlgorithmId algorithm) {
        if (algorithm.jcaName() == null) {
            throw new CryptoException("The software backend does not implement " + algorithm
                    + "; it needs a key source that does (HSM, KMS or a chain-specific signer)");
        }
    }
}
