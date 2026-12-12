package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmBrokenException;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.EvmSigner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.RawTransaction;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Signers that ask the emergency switch")
class GuardedSignersTest {

    private final AlgorithmUseGate refusing = (algorithm, use) -> {
        throw new AlgorithmBrokenException(algorithm, use);
    };

    @Test
    @DisplayName("an EVM signer refuses every signature while its algorithm is BROKEN, but still names its address")
    void evmRefuses() {
        EvmSigner delegate = mock(EvmSigner.class);
        when(delegate.algorithm()).thenReturn(AlgorithmId.ECDSA_SECP256K1);
        when(delegate.address()).thenReturn("0xabc");
        EvmSigner signer = new GuardedEvmSigner(delegate, refusing);

        assertThat(signer.address()).isEqualTo("0xabc");
        assertThatThrownBy(() -> signer.signTransaction(
                RawTransaction.createEtherTransaction(BigInteger.ONE, BigInteger.ONE, BigInteger.TEN, "0x0", BigInteger.ZERO), 1L))
                .isInstanceOf(AlgorithmBrokenException.class).hasMessageContaining("an EVM transaction on chain 1");
        assertThatThrownBy(() -> signer.signDigest(new byte[32])).isInstanceOf(AlgorithmBrokenException.class);
        assertThatThrownBy(() -> signer.signPrefixedHash(new byte[32])).isInstanceOf(AlgorithmBrokenException.class);
        verify(delegate, never()).signTransaction(any(), anyLong());
        verify(delegate, never()).signDigest(any());
    }

    @Test
    @DisplayName("an EVM signer signs as before when the gate lets it through")
    void evmPasses() {
        EvmSigner delegate = mock(EvmSigner.class);
        when(delegate.algorithm()).thenReturn(AlgorithmId.ECDSA_SECP256K1);
        new GuardedEvmSigner(delegate, AlgorithmUseGate.OPEN).signDigest(new byte[32]);
        verify(delegate).signDigest(new byte[32]);
    }

    @Test
    @DisplayName("a chain signer refuses to sign while BROKEN, and still gives its public key")
    void chainRefuses() {
        ChainSigner delegate = mock(ChainSigner.class);
        when(delegate.algorithm()).thenReturn(AlgorithmId.ED25519);
        when(delegate.publicKey()).thenReturn(new byte[]{1, 2});
        ChainSigner signer = new GuardedChainSigner(delegate, refusing);

        assertThat(signer.publicKey()).containsExactly(1, 2);
        assertThat(signer.algorithm()).isEqualTo(AlgorithmId.ED25519);
        assertThatThrownBy(() -> signer.sign(new byte[]{9})).isInstanceOf(AlgorithmBrokenException.class)
                .hasMessageContaining("ed25519");
        verify(delegate, never()).sign(any());
    }

    @Test
    @DisplayName("a chain signer signs as before when the gate lets it through")
    void chainPasses() {
        ChainSigner delegate = mock(ChainSigner.class);
        when(delegate.algorithm()).thenReturn(AlgorithmId.STARK_ECDSA);
        when(delegate.sign(new byte[]{9})).thenReturn(new byte[]{7});
        assertThat(new GuardedChainSigner(delegate, AlgorithmUseGate.OPEN).sign(new byte[]{9})).containsExactly(7);
    }
}
