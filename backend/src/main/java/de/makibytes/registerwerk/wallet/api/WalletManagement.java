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

    /** The keys of a registry smart account, by reference; see {@link #attachSmartAccount}. */
    record SmartAccountKeys(String ecdsaKeyReference, String ecdsaAddress, String pqKeyReference,
                            String pqPublicKeyHex) {
    }

    /**
     * Registers a deployed registry smart account as an EVM wallet whose secp256k1 key and SLH-DSA key live in a
     * PKCS#11 token or a cloud KMS. Before anything is stored the chain must confirm that the account lists exactly
     * these two signers, requires both, and accepts a challenge both keys signed.
     */
    OperatorWallet attachSmartAccount(String name, java.util.UUID chainConfigId, String accountAddress,
                                      OperatorWallet.CustodyType custody, SmartAccountKeys keys,
                                      String recoveryPublicKey,
                                      java.util.UUID actorId, String actorRole);

    /**
     * Replaces the keys a registry smart account requires with the ones named, on chain first. The account keeps its
     * address and roles. Returns once the change is mined.
     */
    OperatorWallet rotateSmartAccountKeys(java.util.UUID walletId, OperatorWallet.CustodyType custody,
                                          SmartAccountKeys keys, java.util.UUID actorId, String actorRole,
                                          java.util.UUID dualControlApproverId);

    // ── Recovery of a registry smart account ──────────────────────────────────
    // The recovery key is offline: a "digest" method answers what it has to sign, the other relays the signature.

    SmartAccountRecovery smartAccountRecovery(java.util.UUID walletId);

    /** What a new recovery key signs before {@link #setSmartAccountRecoveryKey} takes it. */
    String smartAccountRecoveryKeyDigest(java.util.UUID walletId, String recoveryPublicKey, long delaySeconds);

    /** Sets the recovery key, or removes it when {@code recoveryPublicKey} is blank. Needs both current keys. */
    OperatorWallet setSmartAccountRecoveryKey(java.util.UUID walletId, String recoveryPublicKey, long delaySeconds,
                                              String proofHex, java.util.UUID actorId, String actorRole,
                                              java.util.UUID dualControlApproverId);

    /** What the recovery key signs to propose these keys. */
    String smartAccountRecoveryDigest(java.util.UUID walletId, OperatorWallet.CustodyType custody,
                                      SmartAccountKeys keys);

    /** Starts the delay after which {@code keys} can replace the current ones. */
    OperatorWallet proposeSmartAccountRecovery(java.util.UUID walletId, OperatorWallet.CustodyType custody,
                                               SmartAccountKeys keys, String recoverySignatureHex,
                                               java.util.UUID actorId, String actorRole,
                                               java.util.UUID dualControlApproverId);

    /** Puts the proposed keys in place once the delay has passed. */
    OperatorWallet executeSmartAccountRecovery(java.util.UUID walletId, OperatorWallet.CustodyType custody,
                                               SmartAccountKeys keys, java.util.UUID actorId, String actorRole,
                                               java.util.UUID dualControlApproverId);

    /** Refuses a proposed recovery. Needs both current keys. */
    OperatorWallet cancelSmartAccountRecovery(java.util.UUID walletId, java.util.UUID actorId, String actorRole);

}
