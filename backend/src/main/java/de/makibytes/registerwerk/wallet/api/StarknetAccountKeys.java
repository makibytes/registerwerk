package de.makibytes.registerwerk.wallet.api;

/**
 * STARK-curve keys of Starknet operator wallets. Implemented by the blockchain module, which owns the curve.
 * A wallet's address is the address its account contract gets when it is deployed, so it depends on the
 * configured account class hash and is known before the deployment.
 */
public interface StarknetAccountKeys {

    /** A private key (32 bytes, big-endian) and the address of its account. */
    record Key(byte[] privateKey, String accountAddress) {}

    Key generate();

    /** @throws IllegalArgumentException if {@code privateKeyHex} is not a scalar of the STARK curve */
    Key fromPrivateKey(String privateKeyHex);

    /** The x-coordinate of the public point (32 bytes, big-endian) of a private key (32 bytes, big-endian). */
    byte[] publicKey(byte[] privateKey);

    /**
     * The STARK-curve ECDSA signature of a transaction hash (32 bytes, big-endian, below 2^251): {@code r ‖ s}, each
     * 32 bytes big-endian.
     */
    byte[] sign(byte[] privateKey, byte[] messageHash);
}
