package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;

/** A {@link ChainSigner} that asks the emergency switch before every signature; the public key is never refused. */
public final class GuardedChainSigner implements ChainSigner {

    private final ChainSigner delegate;
    private final AlgorithmUseGate gate;

    public GuardedChainSigner(ChainSigner delegate, AlgorithmUseGate gate) {
        this.delegate = delegate;
        this.gate = gate;
    }

    @Override
    public AlgorithmId algorithm() {
        return delegate.algorithm();
    }

    @Override
    public OperatorWallet.CustodyType custody() {
        return delegate.custody();
    }

    @Override
    public byte[] publicKey() {
        return delegate.publicKey();
    }

    @Override
    public byte[] sign(byte[] message) {
        gate.requireUsable(delegate.algorithm(), "signing for a " + delegate.algorithm().id() + " account");
        return delegate.sign(message);
    }
}
