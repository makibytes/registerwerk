package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.wallet.api.EvmSigner;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;

/**
 * An {@link EvmSigner} that asks the emergency switch before every signature: while secp256k1 is declared BROKEN it
 * refuses, unless a break-glass window is open. Looking up the address is not signing and is never refused.
 */
public final class GuardedEvmSigner implements EvmSigner {

    private final EvmSigner delegate;
    private final AlgorithmUseGate gate;

    public GuardedEvmSigner(EvmSigner delegate, AlgorithmUseGate gate) {
        this.delegate = delegate;
        this.gate = gate;
    }

    @Override
    public String address() {
        return delegate.address();
    }

    @Override
    public de.makibytes.registerwerk.crypto.api.AlgorithmId algorithm() {
        return delegate.algorithm();
    }

    @Override
    public byte[] signTransaction(RawTransaction transaction, long chainId) {
        gate.requireUsable(delegate.algorithm(), "signing an EVM transaction on chain " + chainId);
        return delegate.signTransaction(transaction, chainId);
    }

    @Override
    public Sign.SignatureData signDigest(byte[] digest) {
        gate.requireUsable(delegate.algorithm(), "signing an EVM digest");
        return delegate.signDigest(digest);
    }
}
