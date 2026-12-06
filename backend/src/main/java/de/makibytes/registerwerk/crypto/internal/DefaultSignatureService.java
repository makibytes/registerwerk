package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CompositeSignature.Leg;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.PurposePolicy;
import de.makibytes.registerwerk.crypto.api.SignatureService;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.VerifyingKey;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
class DefaultSignatureService implements SignatureService {

    private final CryptoPolicy policy;
    private final KeyRegistry keys;
    private final CryptoMetrics metrics;

    DefaultSignatureService(CryptoPolicy policy, KeyRegistry keys, CryptoMetrics metrics) {
        this.policy = policy;
        this.keys = keys;
        this.metrics = metrics;
    }

    @Override
    public byte[] sign(CryptoPurpose purpose, byte[] data) {
        List<AlgorithmId> suite = policy.purpose(purpose).produce();
        for (AlgorithmId algorithm : suite) {
            if (!policy.state(algorithm).canProduce()) {
                throw new CryptoException(purpose + ": " + algorithm + " is declared BROKEN; no new signatures with it");
            }
        }
        byte[] message = CompositeSignature.signedMessage(purpose, suite, data);
        List<Leg> legs = new ArrayList<>(suite.size());
        for (AlgorithmId algorithm : suite) {
            SigningKey key = keys.activeSigningKey(purpose, algorithm).orElseThrow(() -> new CryptoException(
                    purpose + ": no active " + algorithm + " key; register and activate one"));
            if (key.algorithm() != algorithm) {
                throw new CryptoException(purpose + ": key " + key.kid() + " is " + key.algorithm()
                        + ", not " + algorithm);
            }
            metrics.used(purpose, algorithm, "sign");
            legs.add(new Leg(algorithm, key.kid(), key.sign(message)));
        }
        return new CompositeSignature(purpose, legs).encode();
    }

    @Override
    public VerificationResult verify(CryptoPurpose purpose, byte[] data, byte[] signature) {
        CompositeSignature composite;
        try {
            composite = CompositeSignature.decode(signature);
        } catch (CompositeSignature.MalformedSignatureException e) {
            return invalid(List.of(), e.getMessage());
        }
        if (composite.purpose() != purpose) {
            return invalid(List.of(), "signed for " + composite.purpose() + ", not " + purpose);
        }
        PurposePolicy purposePolicy = policy.purpose(purpose);
        if (!purposePolicy.accepts(composite.algorithms())) {
            return invalid(List.of(), "the suite " + composite.algorithms() + " is not accepted for " + purpose);
        }
        byte[] message = composite.signedMessage(data);
        List<LegResult> results = new ArrayList<>();
        boolean allVerify = true;
        for (Leg leg : composite.legs()) {
            LegStatus status = check(purpose, leg, message);
            results.add(new LegResult(leg.algorithm(), leg.kid(), status));
            metrics.used(purpose, leg.algorithm(), "verify");
            allVerify &= status == LegStatus.VALID || status == LegStatus.VALID_BROKEN_ALGORITHM
                    || status == LegStatus.VALID_COMPROMISED_KEY;
        }
        if (!allVerify) {
            return invalid(results, "a leg does not verify");
        }
        long counting = 0;
        long countingQuantumResistant = 0;
        boolean weakened = false;
        for (LegResult result : results) {
            boolean counts = result.status() == LegStatus.VALID;
            weakened |= !counts || policy.state(result.algorithm()) == AlgorithmState.DEPRECATED;
            if (counts) {
                counting++;
                if (result.algorithm().quantumResistant()) {
                    countingQuantumResistant++;
                }
            }
        }
        if (counting < 1 || countingQuantumResistant < purposePolicy.minUnbrokenPostQuantumLegs()) {
            return new VerificationResult(Outcome.NOT_EVIDENCE, results, "only " + counting
                    + " leg(s) still count, of which " + countingQuantumResistant + " quantum-resistant; the policy needs "
                    + purposePolicy.minUnbrokenPostQuantumLegs());
        }
        return new VerificationResult(weakened ? Outcome.DEGRADED_EVIDENCE : Outcome.EVIDENCE, results, "");
    }

    private LegStatus check(CryptoPurpose purpose, Leg leg, byte[] message) {
        Optional<VerifyingKey> key = keys.verifyingKey(purpose, leg.kid());
        if (key.isEmpty() || !key.get().state().canVerify()) {
            return LegStatus.UNKNOWN_KEY;
        }
        if (key.get().algorithm() != leg.algorithm()) {
            return LegStatus.ALGORITHM_MISMATCH;
        }
        if (!key.get().verify(message, leg.signature())) {
            return LegStatus.BAD_SIGNATURE;
        }
        if (policy.state(leg.algorithm()) == AlgorithmState.BROKEN) {
            return LegStatus.VALID_BROKEN_ALGORITHM;
        }
        return key.get().state() == KeyState.COMPROMISED ? LegStatus.VALID_COMPROMISED_KEY : LegStatus.VALID;
    }

    private static VerificationResult invalid(List<LegResult> legs, String reason) {
        return new VerificationResult(Outcome.INVALID, legs, reason);
    }
}
