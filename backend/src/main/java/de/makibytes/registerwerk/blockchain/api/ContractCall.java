package de.makibytes.registerwerk.blockchain.api;

import org.web3j.abi.datatypes.Function;

/** One call of a batch: the contract and what is called on it. */
public record ContractCall(String contractAddress, Function function) {
}
