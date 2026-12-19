package de.makibytes.registerwerk.webhook.internal;

import de.makibytes.registerwerk.crypto.api.EnvelopeCipher;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Envelope encryption for webhook signing secrets at rest (5D-09). The mechanics live in the crypto module's
 * {@link EnvelopeCipher} (a random data key per secret, wrapped by the platform KEK); this class only binds the
 * subscription id as AAD, so a ciphertext cannot be moved onto another subscription's row.
 *
 * <p>Stored form: {@code enc:v2:...} (self-describing), or {@code enc:v1:...} for values written before v2.
 */
@Component
class WebhookSecretCipher {

    private final EnvelopeCipher cipher;

    WebhookSecretCipher(EnvelopeCipherFactory envelopes, KeyWrapper kekProvider) {
        this.cipher = envelopes.forSecrets(kekProvider);
    }

    static boolean isEncrypted(String stored) {
        return EnvelopeCipher.isEncrypted(stored);
    }

    String encrypt(String plaintext, UUID subscriptionId) {
        return cipher.encrypt(plaintext, aad(subscriptionId));
    }

    /**
     * Decrypts a stored secret. A value without the {@code enc:} prefix is refused (H14 / Wave 5b): the
     * one-off {@link WebhookStartupMaintenance} backfill reads the raw column itself and is the only way off
     * plaintext, so the read path never keeps a plaintext secret working.
     */
    String decrypt(String stored, UUID subscriptionId) {
        try {
            return cipher.decrypt(stored, aad(subscriptionId));
        } catch (IllegalStateException e) {
            throw new IllegalStateException("Webhook secret decryption failed", e.getCause());
        }
    }

    private static String aad(UUID subscriptionId) {
        return "webhook-subscription:" + subscriptionId;
    }
}
