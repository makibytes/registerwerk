package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.PurposePolicy;

import java.util.List;
import java.util.Map;

import static de.makibytes.registerwerk.crypto.api.AlgorithmId.*;
import static de.makibytes.registerwerk.crypto.api.CryptoPurpose.*;

/**
 * What every purpose uses until the operator says otherwise. These are the algorithms the code base used before the
 * crypto module existed, so introducing the module changes nothing by itself; a module that is moved onto it reads
 * its algorithms from here.
 */
final class DefaultPolicy {

    private static final Map<CryptoPurpose, PurposePolicy> DEFAULTS = Map.ofEntries(
            sig(AUDIT_ROW, List.of(ED25519, ML_DSA_65), 1),
            sig(AUDIT_ANCHOR, List.of(ED25519, ML_DSA_65), 1),
            sig(AUDIT_EXPORT, List.of(ED25519, ML_DSA_65), 1),
            // PDF signatures: the algorithm follows the certificate's key. Not Ed25519 (EU validation rules do not
            // authorise EdDSA for signature creation) and not ML-DSA (PDF readers do not accept it yet).
            Map.entry(DOCUMENT_SIGNATURE, new PurposePolicy(DOCUMENT_SIGNATURE, List.of(ECDSA_P384),
                    List.of(List.of(ECDSA_P384), List.of(ECDSA_P256), List.of(RSA_PKCS1_SHA256)), 0)),
            sig(CLAIM_SIGNATURE, List.of(ECDSA_SECP256K1), 0),
            single(SESSION_TOKEN, HMAC_SHA512),
            single(STEP_UP_TOKEN, HMAC_SHA512),
            single(DUAL_CONTROL_TOKEN, HMAC_SHA512),
            single(CHAINCACHE_TOKEN, HMAC_SHA256),
            single(WEBHOOK_MAC, HMAC_SHA256),
            single(TRAVEL_RULE_MAC, HMAC_SHA256),
            single(TOTP, HMAC_SHA1),
            single(SECRET_AT_REST, AES_256_GCM),
            single(WALLET_KEYSTORE, AES_256_GCM),
            single(AUDIT_HASH, SHA_384),
            // SHA-384 verifies too, so a digest written after the operator raises the strength still checks.
            Map.entry(CONTENT_DIGEST, new PurposePolicy(CONTENT_DIGEST, List.of(SHA_256),
                    List.of(List.of(SHA_256), List.of(SHA_384), List.of(SHA_512)), 0)));

    private DefaultPolicy() {
    }

    static PurposePolicy of(CryptoPurpose purpose) {
        PurposePolicy policy = DEFAULTS.get(purpose);
        if (policy == null) {
            throw new IllegalStateException("No default policy for " + purpose);
        }
        return policy;
    }

    private static Map.Entry<CryptoPurpose, PurposePolicy> sig(CryptoPurpose purpose, List<AlgorithmId> suite, int minPq) {
        return Map.entry(purpose, new PurposePolicy(purpose, suite, List.of(suite), minPq));
    }

    private static Map.Entry<CryptoPurpose, PurposePolicy> single(CryptoPurpose purpose, AlgorithmId algorithm) {
        return Map.entry(purpose, new PurposePolicy(purpose, List.of(algorithm), List.of(List.of(algorithm)), 0));
    }
}
