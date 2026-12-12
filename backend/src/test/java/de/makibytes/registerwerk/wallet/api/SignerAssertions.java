package de.makibytes.registerwerk.wallet.api;

import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;

/** What a handed-out signer can be asked about: it is a guard around the custody signer, not that object itself. */
final class SignerAssertions {

    private SignerAssertions() {
    }

    static void assertSignsThrough(EvmSigner handedOut, EvmSigner custody) {
        byte[] digest = new byte[32];
        handedOut.signDigest(digest);
        verify(custody).signDigest(digest);
        clearInvocations(custody);
    }
}
