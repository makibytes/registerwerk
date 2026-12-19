package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.crypto.digests.SHAKEDigest;

/**
 * The message representative μ of FIPS 204 ML-DSA (Algorithm 7, line 6) for a pure signature with an empty context:
 * {@code μ = SHAKE256(SHAKE256(pk, 64) ‖ 0x00 ‖ 0x00 ‖ M, 64)}. A KMS that signs "external μ" signs this instead of the
 * message; the signature is an ordinary ML-DSA signature of {@code M}. Used where the KMS limits the size of a message.
 */
final class MlDsaMu {

    private static final int LENGTH = 64;

    private MlDsaMu() {
    }

    static byte[] of(AlgorithmId algorithm, byte[] spki, byte[] message) {
        int expected = switch (algorithm) {
            case ML_DSA_44 -> 1312;
            case ML_DSA_65 -> 1952;
            case ML_DSA_87 -> 2592;
            default -> throw new CryptoException(algorithm.id() + " is not ML-DSA");
        };
        byte[] publicKey = SubjectPublicKeyInfo.getInstance(spki).getPublicKeyData().getOctets();
        if (publicKey.length != expected) {
            throw new CryptoException("The " + algorithm.id() + " public key has " + publicKey.length + " bytes, not "
                    + expected);
        }
        byte[] tr = shake(publicKey);
        SHAKEDigest shake = new SHAKEDigest(256);
        shake.update(tr, 0, tr.length);
        shake.update((byte) 0);
        shake.update((byte) 0);
        shake.update(message, 0, message.length);
        byte[] mu = new byte[LENGTH];
        shake.doFinal(mu, 0, LENGTH);
        return mu;
    }

    private static byte[] shake(byte[] data) {
        SHAKEDigest shake = new SHAKEDigest(256);
        shake.update(data, 0, data.length);
        byte[] out = new byte[LENGTH];
        shake.doFinal(out, 0, LENGTH);
        return out;
    }
}
