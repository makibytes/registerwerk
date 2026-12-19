package de.makibytes.registerwerk.crypto.web.dto;

import de.makibytes.registerwerk.crypto.api.CryptoKey;

import java.time.Instant;
import java.util.Base64;

/**
 * What anyone may know about a signing key: enough to verify evidence. Where the private key lives (provider, key
 * reference) and why a key was retired are the operator's business and stay out.
 */
public record PublicCryptoKeyResponse(String kid, String purpose, String algorithm, String publicKey,
                                      String fingerprint, String state, Instant activatedAt, Instant verifyOnlyAt,
                                      Instant compromisedAt) {

    public static PublicCryptoKeyResponse from(CryptoKey key) {
        return new PublicCryptoKeyResponse(key.getKid(), key.getPurposeId(), key.getAlgorithmId(),
                Base64.getEncoder().encodeToString(key.getPublicKey()), key.getFingerprint(), key.getState().name(),
                key.getActivatedAt(), key.getVerifyOnlyAt(), key.getCompromisedAt());
    }
}
