package de.makibytes.registerwerk.blockchain.api;

/** The Solana transaction versions the registry can read. */
public final class SolanaTransactionVersions {

    /**
     * The {@code maxSupportedTransactionVersion} of every {@code getTransaction} / {@code getBlock} request.
     * Version 1 (SIMD-0385) is active on mainnet and devnet; a node answers a lower value with error -32015
     * as soon as a version 1 transaction would be in the response.
     */
    public static final int MAX_SUPPORTED = 1;

    private SolanaTransactionVersions() {
    }
}
