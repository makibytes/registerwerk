package de.makibytes.registerwerk.wallet.api;

import java.util.UUID;

/**
 * What the wallet module asks the chain about a registry smart account. Implemented by the blockchain module, which
 * the wallet module cannot depend on.
 */
public interface SmartAccountInspector {

    /**
     * Proves on chain that {@code signer} controls its account there: the account has code, lists exactly these two
     * signers, requires both and accepts a challenge both keys signed. Its recovery key has to be exactly the expected
     * one, and no recovery may be proposed: an unknown recovery key would be a way to take the account over.
     *
     * @param recoveryPublicKey the SLH-DSA public key of the account's recovery key, null when it is to have none
     * @throws IllegalArgumentException if any of that does not hold
     */
    void requireControlled(UUID chainConfigId, SmartAccountSigner signer, byte[] recoveryPublicKey);
}
