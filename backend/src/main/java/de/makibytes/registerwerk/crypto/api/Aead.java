package de.makibytes.registerwerk.crypto.api;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;

/**
 * The authenticated ciphers Registerwerk uses for data at rest, behind one signature. Every envelope, wallet keystore
 * and key wrap goes through here, so a cipher is added or retired in one place. The caller chooses the algorithm (the
 * crypto policy decides which, see {@code EnvelopeCipherFactory}); this class only knows how each one works.
 *
 * <p>Both ciphers take a 256-bit key and a 96-bit nonce and append a 128-bit tag. A nonce must never repeat under a
 * key: callers draw it from a {@code SecureRandom} and use a fresh data key per value.
 */
public final class Aead {

    public static final int KEY_BYTES = 32;
    public static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private Aead() {
    }

    /** True for the algorithms this build implements. */
    public static boolean supports(AlgorithmId algorithm) {
        return algorithm == AlgorithmId.AES_256_GCM || algorithm == AlgorithmId.CHACHA20_POLY1305;
    }

    /** Encrypts and authenticates; returns ciphertext followed by the tag. */
    public static byte[] seal(AlgorithmId algorithm, byte[] key, byte[] nonce, byte[] aad, byte[] plaintext) {
        return run(Cipher.ENCRYPT_MODE, algorithm, key, nonce, aad, plaintext);
    }

    /**
     * Verifies and decrypts.
     *
     * @throws CryptoException when the tag does not verify (wrong key, nonce or AAD, or a changed ciphertext)
     */
    public static byte[] open(AlgorithmId algorithm, byte[] key, byte[] nonce, byte[] aad, byte[] ciphertextAndTag) {
        return run(Cipher.DECRYPT_MODE, algorithm, key, nonce, aad, ciphertextAndTag);
    }

    private static byte[] run(int mode, AlgorithmId algorithm, byte[] key, byte[] nonce, byte[] aad, byte[] input) {
        if (!supports(algorithm)) {
            throw new CryptoException(algorithm + " is not an AEAD this build implements");
        }
        if (key.length != KEY_BYTES || nonce.length != NONCE_BYTES) {
            throw new CryptoException(algorithm + " needs a " + KEY_BYTES + "-byte key and a " + NONCE_BYTES
                    + "-byte nonce");
        }
        try {
            Cipher cipher = Cipher.getInstance(algorithm.jcaName());
            if (algorithm == AlgorithmId.AES_256_GCM) {
                cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            } else {
                cipher.init(mode, new SecretKeySpec(key, "ChaCha20"), new IvParameterSpec(nonce));
            }
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new CryptoException(algorithm + (mode == Cipher.ENCRYPT_MODE ? " encryption" : " decryption") + " failed", e);
        }
    }
}
