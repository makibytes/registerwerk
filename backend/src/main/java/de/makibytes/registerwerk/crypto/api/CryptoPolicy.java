package de.makibytes.registerwerk.crypto.api;

import java.util.Map;

/** The operator's current decisions: what each algorithm is worth, and which algorithms each purpose uses. */
public interface CryptoPolicy {

    AlgorithmState state(AlgorithmId algorithm);

    PurposePolicy purpose(CryptoPurpose purpose);

    /** Every algorithm whose state differs from its built-in default, for display and metrics. */
    Map<AlgorithmId, AlgorithmState> overriddenStates();
}
