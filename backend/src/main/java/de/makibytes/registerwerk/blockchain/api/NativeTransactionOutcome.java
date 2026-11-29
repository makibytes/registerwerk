package de.makibytes.registerwerk.blockchain.api;

/** The outcome of a transaction on a chain whose finalised results are read directly, such as Stellar. */
public record NativeTransactionOutcome(State state, Long blockNumber, String blockHash, String failure) {

    public enum State { PENDING, FINALIZED, FAILED }

    public static NativeTransactionOutcome pending() {
        return new NativeTransactionOutcome(State.PENDING, null, null, null);
    }

    public static NativeTransactionOutcome failed(Long blockNumber, String blockHash, String failure) {
        return new NativeTransactionOutcome(State.FAILED, blockNumber, blockHash, failure);
    }

    public static NativeTransactionOutcome finalized(long blockNumber, String blockHash) {
        return new NativeTransactionOutcome(State.FINALIZED, blockNumber, blockHash, null);
    }
}
