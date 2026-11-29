package de.makibytes.registerwerk.blockchain.api;

import java.util.UUID;

/** Reads the outcome of one submitted Stellar transaction; a closed ledger is final. */
public interface StellarFinalityReader {

    NativeTransactionOutcome read(UUID chainConfigId, String transactionHash);
}
