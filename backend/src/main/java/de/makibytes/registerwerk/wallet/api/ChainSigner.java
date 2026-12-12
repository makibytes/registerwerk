package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;

/**
 * Signs for one wallet on a chain that is not an EVM chain, wherever the key lives (an encrypted keystore today; an
 * HSM or a cloud KMS for Ed25519). Callers hand over what the chain defines as the signed bytes and get the signature
 * back: they never see the key, so moving a wallet to another custody or another algorithm changes nothing in them.
 *
 * <p>What is signed is the chain's own business: the serialised message of a Solana transaction, the hash of a
 * Stellar transaction, the hash of a Starknet transaction. The signature scheme is {@link #algorithm()}.
 */
public interface ChainSigner {

    /** The signature algorithm, an id of the crypto registry (for example {@code ed25519}, {@code stark-ecdsa}). */
    AlgorithmId algorithm();

    /** Where the key lives. */
    OperatorWallet.CustodyType custody();

    /**
     * The public key in the encoding the chain's address derives from: the 32-byte Ed25519 key for Solana and
     * Stellar, the 32-byte x-coordinate of the public point for Starknet.
     */
    byte[] publicKey();

    /**
     * The signature over {@code message}: 64 bytes for Ed25519 (R ‖ S) and for the STARK curve (r ‖ s, both 32 bytes,
     * big-endian). For the STARK curve {@code message} is the 32-byte transaction hash.
     */
    byte[] sign(byte[] message);
}
