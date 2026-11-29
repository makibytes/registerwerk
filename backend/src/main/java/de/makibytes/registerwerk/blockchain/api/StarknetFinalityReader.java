package de.makibytes.registerwerk.blockchain.api;

import java.util.UUID;

/** Reads the outcome of one submitted Starknet transaction. */
public interface StarknetFinalityReader {

    /** {@code INCLUDED}: accepted by the sequencer (L2) but not yet final on L1, which can take hours. */
    enum State { PENDING, INCLUDED, FINALIZED, FAILED }

    record Result(State state, Long blockNumber, String blockHash, String failure) {
        public static Result pending() { return new Result(State.PENDING, null, null, null); }
        public static Result included() { return new Result(State.INCLUDED, null, null, null); }
        public static Result failed(Long blockNumber, String blockHash, String failure) {
            return new Result(State.FAILED, blockNumber, blockHash, failure);
        }
        public static Result finalized(long blockNumber, String blockHash) {
            return new Result(State.FINALIZED, blockNumber, blockHash, null);
        }
    }

    Result read(UUID chainConfigId, String transactionHash);
}
