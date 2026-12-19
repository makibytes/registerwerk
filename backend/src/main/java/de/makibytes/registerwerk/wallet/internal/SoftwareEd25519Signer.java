package de.makibytes.registerwerk.wallet.internal;

import org.p2p.solanaj.utils.TweetNaclFast;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;

import java.util.Arrays;

/** An Ed25519 key decrypted from the wallet's keystore: a Solana wallet's 64-byte secret key or a Stellar seed. */
public final class SoftwareEd25519Signer implements ChainSigner {

    private final byte[] secretKey;
    private final byte[] publicKey;

    /** @param keystoreBytes a 32-byte seed (Stellar) or the 64-byte secret key (seed ‖ public key) of a Solana wallet */
    public SoftwareEd25519Signer(byte[] keystoreBytes) {
        TweetNaclFast.Signature.KeyPair keyPair;
        if (keystoreBytes.length == 32) {
            keyPair = TweetNaclFast.Signature.keyPair_fromSeed(keystoreBytes);
        } else if (keystoreBytes.length == 64) {
            keyPair = TweetNaclFast.Signature.keyPair_fromSecretKey(keystoreBytes);
        } else {
            throw new IllegalStateException("An Ed25519 keystore holds a 32-byte seed or a 64-byte secret key, not "
                    + keystoreBytes.length + " bytes");
        }
        this.secretKey = keyPair.getSecretKey();
        this.publicKey = keyPair.getPublicKey();
    }

    @Override
    public AlgorithmId algorithm() {
        return AlgorithmId.ED25519;
    }

    @Override
    public OperatorWallet.CustodyType custody() {
        return OperatorWallet.CustodyType.SOFTWARE;
    }

    @Override
    public byte[] publicKey() {
        return publicKey.clone();
    }

    @Override
    public byte[] sign(byte[] message) {
        return new TweetNaclFast.Signature(new byte[0], secretKey).detached(message);
    }

    @Override
    public String toString() {
        return "SoftwareEd25519Signer[" + Arrays.hashCode(publicKey) + "]";
    }
}
