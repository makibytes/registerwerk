package de.makibytes.registerwerk.wallet.api;

import static de.makibytes.registerwerk.wallet.api.SignerAssertions.assertSignsThrough;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.internal.KmsEvmSigner;
import de.makibytes.registerwerk.wallet.internal.KmsSignerService;
import de.makibytes.registerwerk.wallet.internal.Pkcs11HsmService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("WalletSigner - a signer for one named EVM wallet, independent of any chain default")
class WalletSignerForWalletTest {

    private static final String KEY = "projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1";
    private static final String ADDRESS = "0x" + "cd".repeat(20);

    private final WalletChainDefaultRepository defaults = mock(WalletChainDefaultRepository.class);
    private final OperatorWalletRepository wallets = mock(OperatorWalletRepository.class);
    private final WalletStorage storage = mock(WalletStorage.class);
    private final KmsSignerService kms = mock(KmsSignerService.class);
    private final WalletSigner signer = new WalletSigner(defaults, wallets, storage, mock(Pkcs11HsmService.class), kms, mock(StarknetAccountKeys.class),
            mock(de.makibytes.registerwerk.crypto.api.CustodyKeys.class),
            de.makibytes.registerwerk.crypto.api.AlgorithmUseGate.OPEN,
            mock(de.makibytes.registerwerk.wallet.api.WalletKeyRepository.class));

    private OperatorWallet wallet(UUID id, OperatorWallet.WalletType type, OperatorWallet.CustodyType custody) {
        OperatorWallet wallet = mock(OperatorWallet.class);
        when(wallet.getId()).thenReturn(id);
        when(wallet.getName()).thenReturn("voucher");
        when(wallet.getType()).thenReturn(type);
        when(wallet.getCustodyType()).thenReturn(custody);
        when(wallet.getKeyReference()).thenReturn(KEY);
        when(wallet.getAddress()).thenReturn(ADDRESS);
        when(wallets.findById(id)).thenReturn(Optional.of(wallet));
        return wallet;
    }

    @Test
    @DisplayName("a KMS-custodied EVM wallet is signed by the KMS signer, cached, with no keystore read")
    void kmsWalletById() {
        UUID id = UUID.randomUUID();
        wallet(id, OperatorWallet.WalletType.EVM, OperatorWallet.CustodyType.KMS);
        KmsEvmSigner kmsSigner = mock(KmsEvmSigner.class);
        when(kms.signerFor(KEY, ADDRESS)).thenReturn(kmsSigner);

        EvmSigner handedOut = signer.evmSignerForWallet(id);
        assertThat(signer.evmSignerForWallet(id)).isSameAs(handedOut);
        assertSignsThrough(handedOut, kmsSigner);

        verify(kms, times(1)).signerFor(KEY, ADDRESS);
        verifyNoInteractions(storage);
    }

    @Test
    @DisplayName("a wallet of another key type is refused: its bytes must never become an EVM signing key")
    void nonEvmWalletRefused() {
        UUID id = UUID.randomUUID();
        wallet(id, OperatorWallet.WalletType.SOLANA, OperatorWallet.CustodyType.SOFTWARE);

        assertThatThrownBy(() -> signer.evmSignerForWallet(id))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SOLANA")
                .hasMessageContaining("EVM");
        verifyNoInteractions(storage);
    }

    @Test
    @DisplayName("an unknown wallet id fails loudly")
    void unknownWallet() {
        UUID id = UUID.randomUUID();
        when(wallets.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> signer.evmSignerForWallet(id)).isInstanceOf(EntityNotFoundException.class);
    }
}
