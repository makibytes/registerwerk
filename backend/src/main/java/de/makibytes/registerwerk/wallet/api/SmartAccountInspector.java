package de.makibytes.registerwerk.wallet.api;

import java.util.UUID;

/**
 * What the wallet module asks the chain about a registry smart account. Implemented by the blockchain module, which
 * the wallet module cannot depend on.
 */
public interface SmartAccountInspector {

    /**
     * Proves on chain that {@code signer} controls its account there: the account has code, lists exactly these two
     * signers, requires both and accepts a challenge both keys signed.
     *
     * @throws IllegalArgumentException if any of that does not hold
     */
    void requireControlled(UUID chainConfigId, SmartAccountSigner signer);
}
