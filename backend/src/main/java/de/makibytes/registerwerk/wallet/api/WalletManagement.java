package de.makibytes.registerwerk.wallet.api;

import java.util.UUID;

/** Public wallet-module boundary for enrolling an existing opaque PKCS#11 or cloud-KMS key. */
public interface WalletManagement {
    OperatorWallet attachHsm(String name, String keyAlias, String address,
                             UUID actorId, String actorRole);

    /**
     * Registers an existing non-exportable cloud-KMS secp256k1 key (T7-05). The address is derived
     * from the KMS public key; a supplied {@code expectedAddress} must match it.
     */
    OperatorWallet attachKms(String name, String keyReference, String expectedAddress,
                             UUID actorId, String actorRole);

    /**
     * Registers an existing non-exportable Ed25519 key of a PKCS#11 token or a cloud KMS as a Solana or Stellar
     * wallet. The address is derived from the public key, which a cloud KMS reports itself; for a PKCS#11 token
     * {@code publicKeyHex} (32 bytes) is required. A challenge signature proves the key signs for that public key.
     */
    OperatorWallet attachKey(String name, OperatorWallet.WalletType type, OperatorWallet.CustodyType custody,
                             String keyReference, String publicKeyHex, UUID actorId, String actorRole);
}
