package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.wallet.api.ChainSigner;
import org.stellar.sdk.AbstractTransaction;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.xdr.DecoratedSignature;
import org.stellar.sdk.xdr.Signature;

/**
 * Signs a Stellar transaction with a key that stays in the wallet module. The SDK's own signing needs the seed; this
 * signs the transaction hash through the {@link ChainSigner} and attaches the result the way the SDK does.
 */
public final class StellarSigning {

    private StellarSigning() {
    }

    /** The account's public identity (it holds no secret). */
    public static KeyPair account(ChainSigner signer) {
        return KeyPair.fromPublicKey(signer.publicKey());
    }

    public static void sign(AbstractTransaction transaction, ChainSigner signer) {
        byte[] signature = signer.sign(transaction.hash());
        if (signature.length != 64) {
            throw new IllegalStateException("The signer returned a " + signature.length + "-byte signature; "
                    + "an Ed25519 signature is 64 bytes");
        }
        transaction.addSignature(DecoratedSignature.builder()
                .hint(account(signer).getSignatureHint())
                .signature(new Signature(signature))
                .build());
    }
}
