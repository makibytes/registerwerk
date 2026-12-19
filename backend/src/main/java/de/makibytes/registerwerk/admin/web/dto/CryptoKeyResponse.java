package de.makibytes.registerwerk.admin.web.dto;

import de.makibytes.registerwerk.crypto.api.CryptoKey;

import java.time.Instant;
import java.util.Base64;

/** A key of the registry. Public material only: the public key and where the private key lives, never the key. */
public record CryptoKeyResponse(String kid, String purpose, String algorithm, String provider, String keyRef,
                                String publicKey, String fingerprint, String state, Instant createdAt,
                                Instant activatedAt, Instant verifyOnlyAt, Instant compromisedAt,
                                String compromiseReason, String certificateChain, Instant certificateSetAt) {

    public static CryptoKeyResponse from(CryptoKey key) {
        return new CryptoKeyResponse(key.getKid(), key.getPurposeId(), key.getAlgorithmId(), key.getProvider(),
                key.getKeyRef(), Base64.getEncoder().encodeToString(key.getPublicKey()), key.getFingerprint(),
                key.getState().name(), key.getCreatedAt(), key.getActivatedAt(), key.getVerifyOnlyAt(),
                key.getCompromisedAt(), key.getCompromiseReason(), key.getCertificateChain(), key.getCertificateSetAt());
    }
}
