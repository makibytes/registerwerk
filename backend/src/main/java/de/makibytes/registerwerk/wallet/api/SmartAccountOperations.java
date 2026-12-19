package de.makibytes.registerwerk.wallet.api;

import java.util.UUID;

/**
 * What a registry smart account does about itself: transactions that return once mined, and the digests of its
 * recovery. Implemented by the blockchain module.
 */
public interface SmartAccountOperations {

    /**
     * Runs an operation that changes nothing. It shows that a transaction signed by both keys and paid by the chain's
     * gas payer goes through, which the handover of roles to the account asks for.
     *
     * @return the transaction hash
     */
    String proveOperable(UUID chainConfigId, SmartAccountSigner signer);

    /**
     * Makes the account require {@code next}'s two keys instead of {@code current}'s: the current keys sign the
     * change, each new key proves it can sign. The account's address, and so every role it holds, stays.
     *
     * @return the transaction hash
     */
    String rotate(UUID chainConfigId, SmartAccountSigner current, SmartAccountSigner next);

    // ── Recovery ─────────────────────────────────────────────────────────────
    // The recovery key is kept offline: this backend computes what it has to sign and relays the signature.

    SmartAccountRecovery recovery(UUID chainConfigId, String account);

    /** The digest (hex) a new recovery key signs before {@link #setRecoveryKey} can set it. */
    String recoveryKeyDigest(UUID chainConfigId, String account, byte[] recoveryPublicKey, long delaySeconds);

    /**
     * Sets the account's recovery key, or removes it when {@code recoveryPublicKey} is null (delay 0, no proof). The
     * account does this itself, so it takes both current keys.
     *
     * @return the transaction hash
     */
    String setRecoveryKey(UUID chainConfigId, SmartAccountSigner current, byte[] recoveryPublicKey, long delaySeconds,
                          byte[] proof);

    /** The digest (hex) the recovery key signs to propose {@code next}'s keys. */
    String recoveryDigest(UUID chainConfigId, SmartAccountSigner next);

    /** Proposes {@code next}'s keys, sent by the gas payer; the current keys are not needed. */
    String proposeRecovery(UUID chainConfigId, SmartAccountSigner next, byte[] recoverySignature);

    /** Puts the proposed keys of {@code next} in place once the delay has passed; sent by the gas payer. */
    String executeRecovery(UUID chainConfigId, SmartAccountSigner next);

    /** Refuses a proposed recovery; the account does this itself, so it takes both current keys. */
    String cancelRecovery(UUID chainConfigId, SmartAccountSigner current);
}
