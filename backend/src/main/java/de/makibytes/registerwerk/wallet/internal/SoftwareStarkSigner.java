package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.StarknetAccountKeys;

/** A STARK-curve key decrypted from the wallet's keystore; the curve arithmetic is the blockchain module's. */
public final class SoftwareStarkSigner implements ChainSigner {

    private final byte[] privateKey;
    private final byte[] publicKey;
    private final StarknetAccountKeys curve;

    public SoftwareStarkSigner(byte[] privateKey, StarknetAccountKeys curve) {
        this.privateKey = privateKey.clone();
        this.curve = curve;
        this.publicKey = curve.publicKey(this.privateKey);
    }

    @Override
    public AlgorithmId algorithm() {
        return AlgorithmId.STARK_ECDSA;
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
        return curve.sign(privateKey, message);
    }

    @Override
    public String toString() {
        return "SoftwareStarkSigner";
    }
}
