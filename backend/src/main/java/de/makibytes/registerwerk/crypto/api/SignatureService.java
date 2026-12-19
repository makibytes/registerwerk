package de.makibytes.registerwerk.crypto.api;

import java.util.List;

/** Signs and verifies by purpose; single and composite signatures use the same {@code RWS2} container. */
public interface SignatureService {

    /**
     * Signs with every leg of the purpose's produce suite.
     *
     * @throws CryptoException when a leg is declared BROKEN or has no active key
     */
    byte[] sign(CryptoPurpose purpose, byte[] data);

    VerificationResult verify(CryptoPurpose purpose, byte[] data, byte[] signature);

    record VerificationResult(Outcome outcome, List<LegResult> legs, String reason) {

        public VerificationResult {
            legs = List.copyOf(legs);
        }

        /** True when the signature may be relied on as evidence, possibly with a weakened leg. */
        public boolean isEvidence() {
            return outcome == Outcome.EVIDENCE || outcome == Outcome.DEGRADED_EVIDENCE;
        }
    }

    record LegResult(AlgorithmId algorithm, String kid, LegStatus status) {
    }

    enum Outcome {
        /** Every leg verifies and none is deprecated, broken or compromised. */
        EVIDENCE,
        /** Evidence, but a leg is deprecated, broken or compromised and the rest carry the trust. */
        DEGRADED_EVIDENCE,
        /** Every leg verifies cryptographically, but too few unbroken legs remain to rely on it. */
        NOT_EVIDENCE,
        /** Malformed, wrong purpose, a suite the policy does not accept, or a leg that does not verify. */
        INVALID
    }

    enum LegStatus {
        VALID,
        /** Verifies, but the algorithm is declared BROKEN: it does not count. */
        VALID_BROKEN_ALGORITHM,
        /** Verifies, but the key is marked compromised: it does not count. */
        VALID_COMPROMISED_KEY,
        BAD_SIGNATURE,
        UNKNOWN_KEY,
        ALGORITHM_MISMATCH
    }
}
