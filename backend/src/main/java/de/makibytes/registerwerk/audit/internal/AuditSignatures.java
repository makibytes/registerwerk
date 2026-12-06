package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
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
 * provider's own key decide.
 */
@Component
class AuditSignatures {

    private final SignatureService signatures;
    private final KeyRegistry keys;
    private final Optional<SigningKeyProvider> provider;

    AuditSignatures(SignatureService signatures, KeyRegistry keys, Optional<SigningKeyProvider> provider) {
        this.signatures = signatures;
        this.keys = keys;
        this.provider = provider;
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
        if (CompositeSignature.looksLike(signature)) {
            SignatureService.VerificationResult result = signatures.verify(purpose, data, signature);
            if (result.isEvidence()) {
                return null;
            }
            return "RWS2 signature is " + result.outcome() + (result.reason().isEmpty() ? "" : " (" + result.reason() + ")")
                    + result.legs().stream().map(l -> l.algorithm() + "@" + l.kid() + "=" + l.status())
                    .collect(Collectors.joining(", ", " [", "]"));
        }
        if (!legacyHybrid) {
            return legacyLeg(purpose, AlgorithmId.ED25519, data, signature,
                    () -> provider.map(p -> p.verifyEd25519(data, signature)).orElse(false))
                    ? null : "Ed25519 signature does not verify";
        }
        Optional<HybridSignature.Parts> parts = HybridSignature.parse(signature);
        if (parts.isEmpty()) {
            return "not an RWH1 hybrid signature";
        }
        boolean both = legacyLeg(purpose, AlgorithmId.ED25519, data, parts.get().ed25519(),
                () -> provider.map(p -> p.verifyEd25519(data, parts.get().ed25519())).orElse(false))
                && legacyLeg(purpose, AlgorithmId.ML_DSA_65, data, parts.get().mlDsa65(),
                () -> provider.map(p -> p.verify(data, signature)).orElse(false));
        return both ? null : "RWH1 hybrid signature does not verify under any registered key";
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
