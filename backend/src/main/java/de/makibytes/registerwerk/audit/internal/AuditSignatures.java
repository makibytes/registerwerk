package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SignatureService;
import de.makibytes.registerwerk.crypto.api.VerifyingKey;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * The audit trail's signatures, by way of the crypto module.
 *
 * <p>New rows and anchors carry an {@code RWS2} signature that names its algorithms and keys, checked under the
 * crypto policy. Rows from before ({@code RWH1} hybrid, or Ed25519 alone) name no key: they are checked against
 * every key the registry holds for the purpose, so replacing the signing key does not break them. Only when the
 * registry holds no key of an algorithm at all (before the first start with the registry) does the configured
 * provider's own key decide. A leg in an algorithm declared {@code BROKEN} still verifies but does not count, in the
 * old formats as in RWS2.
 */
@Component
class AuditSignatures {

    private final SignatureService signatures;
    private final KeyRegistry keys;
    private final Optional<SigningKeyProvider> provider;
    private final CryptoPolicy policy;

    AuditSignatures(SignatureService signatures, KeyRegistry keys, Optional<SigningKeyProvider> provider,
                    CryptoPolicy policy) {
        this.signatures = signatures;
        this.keys = keys;
        this.provider = provider;
        this.policy = policy;
    }

    /** What a signature is worth as evidence. */
    enum Standing {
        /** Verifies, and enough of it still counts. */
        EVIDENCE,
        /**
         * Verifies, but too little of it still counts (algorithms declared broken, keys marked compromised): evidence
         * only where an evidence renewal made before covers it.
         */
        NOT_EVIDENCE,
        /** Does not verify, is malformed, or names an unknown key or a suite the policy does not accept. */
        INVALID
    }

    record Check(Standing standing, String problem) {

        static final Check EVIDENCE = new Check(Standing.EVIDENCE, null);

        boolean evidence() {
            return standing == Standing.EVIDENCE;
        }
    }

    byte[] sign(CryptoPurpose purpose, byte[] data) {
        return signatures.sign(purpose, data);
    }

    /**
     * @param legacyHybrid how a signature without the {@code RWS2} magic is read: {@code RWH1} hybrid (rows of
     *                     canon version 3) or Ed25519 alone (older)
     * @return null when the signature counts as evidence, otherwise why not
     */
    String problem(CryptoPurpose purpose, boolean legacyHybrid, byte[] data, byte[] signature) {
        return check(purpose, legacyHybrid, data, signature).problem();
    }

    /**
     * @param legacyHybrid how a signature without the {@code RWS2} magic is read: {@code RWH1} hybrid (rows of
     *                     canon version 3) or Ed25519 alone (older)
     */
    Check check(CryptoPurpose purpose, boolean legacyHybrid, byte[] data, byte[] signature) {
        if (CompositeSignature.looksLike(signature)) {
            SignatureService.VerificationResult result = signatures.verify(purpose, data, signature);
            if (result.isEvidence()) {
                return Check.EVIDENCE;
            }
            return new Check(result.outcome() == SignatureService.Outcome.NOT_EVIDENCE ? Standing.NOT_EVIDENCE : Standing.INVALID,
                    "RWS2 signature is " + result.outcome() + (result.reason().isEmpty() ? "" : " (" + result.reason() + ")")
                    + result.legs().stream().map(l -> l.algorithm() + "@" + l.kid() + "=" + l.status())
                    .collect(Collectors.joining(", ", " [", "]")));
        }
        if (!legacyHybrid) {
            if (!legacyLeg(purpose, AlgorithmId.ED25519, data, signature,
                    () -> provider.map(p -> p.verifyEd25519(data, signature)).orElse(false))) {
                return new Check(Standing.INVALID, "Ed25519 signature does not verify");
            }
            return broken(AlgorithmId.ED25519)
                    ? new Check(Standing.NOT_EVIDENCE, "Ed25519 signature is NOT_EVIDENCE (Ed25519 is declared BROKEN)")
                    : Check.EVIDENCE;
        }
        Optional<HybridSignature.Parts> parts = HybridSignature.parse(signature);
        if (parts.isEmpty()) {
            return new Check(Standing.INVALID, "not an RWH1 hybrid signature");
        }
        boolean both = legacyLeg(purpose, AlgorithmId.ED25519, data, parts.get().ed25519(),
                () -> provider.map(p -> p.verifyEd25519(data, parts.get().ed25519())).orElse(false))
                && legacyLeg(purpose, AlgorithmId.ML_DSA_65, data, parts.get().mlDsa65(),
                () -> provider.map(p -> p.verify(data, signature)).orElse(false));
        if (!both) {
            return new Check(Standing.INVALID, "RWH1 hybrid signature does not verify under any registered key");
        }
        return broken(AlgorithmId.ED25519) && broken(AlgorithmId.ML_DSA_65)
                ? new Check(Standing.NOT_EVIDENCE, "RWH1 hybrid signature is NOT_EVIDENCE (Ed25519 and ML-DSA-65 are declared BROKEN)")
                : Check.EVIDENCE;
    }

    private boolean broken(AlgorithmId algorithm) {
        return policy.state(algorithm) == AlgorithmState.BROKEN;
    }

    private boolean legacyLeg(CryptoPurpose purpose, AlgorithmId algorithm, byte[] data, byte[] signature,
                              BooleanSupplier providerFallback) {
        List<VerifyingKey> registered = keys.verifyingKeys(purpose, algorithm);
        if (registered.isEmpty()) {
            return providerFallback.getAsBoolean();
        }
        return registered.stream()
                .filter(key -> key.state() != KeyState.COMPROMISED)
                .anyMatch(key -> key.verify(data, signature));
    }
}
