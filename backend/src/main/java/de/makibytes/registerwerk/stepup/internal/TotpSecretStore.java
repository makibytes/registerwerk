package de.makibytes.registerwerk.stepup.internal;

import de.makibytes.registerwerk.crypto.api.EnvelopeCipher;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Encrypts TOTP secrets at rest with the platform KEK (K3, 6-09), using the same envelope scheme as
 * webhook secrets. The user id is the AAD, so a ciphertext cannot be copied to another user's row.
 */
@Component
class TotpSecretStore implements de.makibytes.registerwerk.stepup.api.TotpSecrets {

    private final EnvelopeCipher cipher;
    private final KeyWrapper kek;

    /** @param kek the platform KEK (the wallet module's {@code KekProvider}, seen through the crypto module's contract) */
    TotpSecretStore(EnvelopeCipherFactory envelopes, KeyWrapper kek) {
        this.kek = kek;
        this.cipher = envelopes.forSecrets(kek);
    }

    @Override
    public String encrypt(UUID userId, String base32Secret) {
        return cipher.encrypt(base32Secret, aad(userId));
    }

    /**
     * Decrypts. A value without the {@code enc:} prefix is refused (H14): plaintext is never accepted, and
     * {@link TotpSecretFormatCheck} refuses to start while any is stored.
     */
    String decrypt(UUID userId, String stored) {
        try {
            return cipher.decrypt(stored, aad(userId));
        } catch (IllegalStateException e) {
            throw new IllegalStateException("TOTP secret decryption failed", e.getCause());
        }
    }

    boolean isEncrypted(String stored) {
        return EnvelopeCipher.isEncrypted(stored);
    }

    @Override
    public String kid() {
        return kek.keyId();
    }

    private static String aad(UUID userId) {
        return "totp-secret:" + userId;
    }
}
