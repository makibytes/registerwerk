package de.makibytes.registerwerk.blockchain.internal.deploy;

/** A JSON-RPC error answered by a Starknet node. */
final class StarknetRpcException extends RuntimeException {

    /** {@code CONTRACT_NOT_FOUND} of the Starknet JSON-RPC specification. */
    static final int CONTRACT_NOT_FOUND = 20;
    static final int TXN_HASH_NOT_FOUND = 29;

    private final int code;

    StarknetRpcException(int code, String message) {
        super(message);
        this.code = code;
    }

    int code() {
        return code;
    }
}
