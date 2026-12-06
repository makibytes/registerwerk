package de.makibytes.registerwerk.crypto.api;

import javax.crypto.KDF;
import javax.crypto.spec.HKDFParameterSpec;
import java.security.GeneralSecurityException;

/** Key derivation, so that no module calls {@code KDF.getInstance} itself. */
public final class Kdf {

    private Kdf() {
    }

    /**
     * HKDF (RFC 5869) with HMAC-SHA-384: extract with {@code salt}, expand with {@code info} to {@code length} bytes.
     * Used for deriving a key-encryption key from a configured secret (the dev KEK provider); the relayer's
     * {@code kekProvider.ts} implements the same derivation and a shared vector pins both.
     */
    public static byte[] hkdfSha384(byte[] salt, byte[] ikm, byte[] info, int length) {
        try {
            return KDF.getInstance("HKDF-SHA384").deriveData(HKDFParameterSpec.ofExtract()
                    .addSalt(salt).addIKM(ikm).thenExpand(info, length));
        } catch (GeneralSecurityException e) {
            throw new CryptoException("HKDF-SHA384 is not available", e);
        }
    }
}
