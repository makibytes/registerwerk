package de.makibytes.registerwerk.blockchain.web.dto;

/**
 * Everything the frontends' {@code FheClientService} needs to read + userDecrypt a confidential
 * balance directly against Zama's relayer, client-side: which contract, on which chain. Everything
 * else the SDK needs (host-contract addresses, relayer URL) comes from {@code @zama-fhe/sdk}'s
 * chain presets — this backend does not re-serve those constants.
 */
public record ConfidentialContextResponse(String contractAddress, String chain, String network, Long chainId) {}
