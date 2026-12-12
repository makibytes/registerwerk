package de.makibytes.registerwerk.wallet.api;

import java.util.UUID;

/**
 * Transactions a registry smart account sends about itself. Implemented by the blockchain module; each returns once
 * the transaction is mined.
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
}
