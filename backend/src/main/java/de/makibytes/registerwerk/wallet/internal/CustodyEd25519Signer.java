package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;

/** An Ed25519 key that stays in a PKCS#11 token or a cloud KMS: the wallet module only holds the reference. */
public final class CustodyEd25519Signer implements ChainSigner {

    private final SigningKey key;
    private final byte[] publicKey;
    private final OperatorWallet.CustodyType custody;

    public CustodyEd25519Signer(SigningKey key, byte[] publicKey, OperatorWallet.CustodyType custody) {
        if (key.algorithm() != AlgorithmId.ED25519) {
            throw new IllegalArgumentException("Not an Ed25519 key: " + key.algorithm().id());
        }
        this.key = key;
        this.publicKey = publicKey.clone();
        this.custody = custody;
    }

    @Override
    public AlgorithmId algorithm() {
        return AlgorithmId.ED25519;
    }

    @Override
    public OperatorWallet.CustodyType custody() {
        return custody;
    }

    @Override
    public byte[] publicKey() {
        return publicKey.clone();
    }

    @Override
    public byte[] sign(byte[] message) {
        byte[] signature = key.sign(message);
        if (signature.length != 64) {
            throw new IllegalStateException("The " + custody + " custody returned a " + signature.length
                    + "-byte Ed25519 signature; it is 64 bytes");
        }
        return signature;
    }

    @Override
    public String toString() {
        return "CustodyEd25519Signer[" + custody + "]";
    }
}
