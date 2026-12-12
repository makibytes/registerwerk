package de.makibytes.registerwerk.crypto.api;

/**
 * The emergency switch for operations that sign with a key whose algorithm the chain, not this registry, dictates
 * (the secp256k1 key of an EVM wallet, the Ed25519 key of a Solana wallet). Policy-driven code asks the policy for a
 * suite and never meets a broken algorithm; a wallet cannot choose, so each signature passes through this gate
 * instead.
 *
 * <p>While an algorithm is {@link AlgorithmState#BROKEN} the gate refuses, unless an administrator opened a
 * {@linkplain AlgorithmOverrides break-glass override} for it, which is counted and logged on every use.
 */
public interface AlgorithmUseGate {

    /**
     * @param use what is about to be signed, for the message and the metric (for example {@code an EVM transaction})
     * @throws AlgorithmBrokenException if the algorithm is BROKEN and no override is open
     */
    void requireUsable(AlgorithmId algorithm, String use);

    /** A gate that lets everything through, for code under test that does not exercise the emergency switch. */
    AlgorithmUseGate OPEN = (algorithm, use) -> { };
}
