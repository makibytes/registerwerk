package de.makibytes.registerwerk.crypto.api;

/**
 * What the operator currently believes about an algorithm. The state is configuration
 * ({@code registerwerk.crypto.algorithm-states}), so declaring an algorithm {@link #BROKEN} is a deployment change,
 * not a code change.
 */
public enum AlgorithmState {

    /** Preferred for new data. */
    RECOMMENDED,
    /** Sound and in use. */
    ACCEPTED,
    /** Still verifies, but is being phased out: every use is counted and logged. */
    DEPRECATED,
    /** No longer trusted: never produced, and never counted as evidence by a verifier. */
    BROKEN;

    public boolean canProduce() {
        return this != BROKEN;
    }

    /** True when a signature or digest of this algorithm may still count as evidence. */
    public boolean canVerify() {
        return this != BROKEN;
    }
}
