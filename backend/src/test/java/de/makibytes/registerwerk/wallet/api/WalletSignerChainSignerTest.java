package de.makibytes.registerwerk.wallet.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.wallet.internal.KmsSignerService;
import de.makibytes.registerwerk.wallet.internal.Pkcs11HsmService;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.utils.TweetNaclFast;

@DisplayName("WalletSigner - signers for Solana, Stellar and Starknet wallets never hand out the key")
class WalletSignerChainSignerTest {

    private final WalletChainDefaultRepository defaults = mock(WalletChainDefaultRepository.class);
    private final OperatorWalletRepository wallets = mock(OperatorWalletRepository.class);
    private final WalletStorage storage = mock(WalletStorage.class);
    private final StarknetAccountKeys curve = mock(StarknetAccountKeys.class);
    private final de.makibytes.registerwerk.crypto.api.CustodyKeys custody =
            mock(de.makibytes.registerwerk.crypto.api.CustodyKeys.class);
    private final WalletSigner signer = new WalletSigner(defaults, wallets, storage, mock(Pkcs11HsmService.class),
            mock(KmsSignerService.class), curve, custody,
            de.makibytes.registerwerk.crypto.api.AlgorithmUseGate.OPEN,
            mock(de.makibytes.registerwerk.wallet.api.WalletKeyRepository.class));

    private final UUID chain = UUID.randomUUID();
    private final UUID walletId = UUID.randomUUID();

    private OperatorWallet holder(WalletRole role, OperatorWallet.WalletType type, OperatorWallet.CustodyType custody) {
        OperatorWallet wallet = mock(OperatorWallet.class);
        when(wallet.getId()).thenReturn(walletId);
        when(wallet.getName()).thenReturn("w");
        when(wallet.getType()).thenReturn(type);
        when(wallet.getCustodyType()).thenReturn(custody);
        when(wallet.getKeystorePath()).thenReturn("wallets/w.bin");
        when(wallets.findById(walletId)).thenReturn(Optional.of(wallet));
        WalletChainDefault def = mock(WalletChainDefault.class);
        when(def.getWallet()).thenReturn(wallet);
        when(defaults.findByChainConfigIdAndRole(chain, role)).thenReturn(Optional.of(def));
        return wallet;
    }

    @Test
    @DisplayName("a Solana signer signs as the wallet's key and the key is read from the keystore once")
    void solanaSigner() {
        Account account = new Account();
        holder(WalletRole.DEPLOYER, OperatorWallet.WalletType.SOLANA, OperatorWallet.CustodyType.SOFTWARE);
        when(storage.loadRawKey("wallets/w.bin")).thenAnswer(i -> account.getSecretKey());

        ChainSigner first = signer.solanaSignerForChain(chain, WalletRole.DEPLOYER);
        ChainSigner second = signer.solanaSignerForChain(chain, WalletRole.DEPLOYER);

        assertThat(second).isSameAs(first);
        assertThat(first.algorithm()).isEqualTo(AlgorithmId.ED25519);
        assertThat(first.custody()).isEqualTo(OperatorWallet.CustodyType.SOFTWARE);
        assertThat(first.publicKey()).isEqualTo(account.getPublicKey().toByteArray());
        byte[] message = "register".getBytes();
        assertThat(new TweetNaclFast.Signature(account.getPublicKey().toByteArray(), new byte[64])
                .detached_verify(message, first.sign(message))).isTrue();
        verify(storage, times(1)).loadRawKey("wallets/w.bin");

        signer.evict(walletId);
        signer.solanaSignerForChain(chain, WalletRole.DEPLOYER);
        verify(storage, times(2)).loadRawKey("wallets/w.bin");
    }

    @Test
    @DisplayName("a Stellar signer is made from the 32-byte seed")
    void stellarSigner() {
        holder(WalletRole.TOKEN_AGENT, OperatorWallet.WalletType.STELLAR, OperatorWallet.CustodyType.SOFTWARE);
        byte[] seed = new byte[32];
        Arrays.fill(seed, (byte) 7);
        when(storage.loadRawKey("wallets/w.bin")).thenAnswer(i -> seed.clone());

        ChainSigner stellar = signer.stellarSignerForChain(chain, WalletRole.TOKEN_AGENT);

        assertThat(stellar.publicKey())
                .isEqualTo(TweetNaclFast.Signature.keyPair_fromSeed(seed).getPublicKey());
    }

    @Test
    @DisplayName("a Starknet signer asks the curve code for the public key and the signatures")
    void starknetSigner() {
        holder(WalletRole.DEPLOYER, OperatorWallet.WalletType.STARKNET, OperatorWallet.CustodyType.SOFTWARE);
        byte[] privateKey = new byte[32];
        privateKey[31] = 5;
        byte[] publicKey = new byte[32];
        publicKey[0] = 9;
        byte[] signature = new byte[64];
        signature[63] = 1;
        when(storage.loadRawKey("wallets/w.bin")).thenAnswer(i -> privateKey.clone());
        when(curve.publicKey(privateKey)).thenReturn(publicKey);
        when(curve.sign(privateKey, new byte[32])).thenReturn(signature);

        ChainSigner starknet = signer.starknetSignerForChain(chain, WalletRole.DEPLOYER);

        assertThat(starknet.algorithm()).isEqualTo(AlgorithmId.STARK_ECDSA);
        assertThat(starknet.publicKey()).isEqualTo(publicKey);
        assertThat(starknet.sign(new byte[32])).isEqualTo(signature);
    }

    @Test
    @DisplayName("another chain type's wallet is refused: its bytes are never used as the key")
    void wrongWalletType() {
        holder(WalletRole.DEPLOYER, OperatorWallet.WalletType.EVM, OperatorWallet.CustodyType.SOFTWARE);

        assertThatThrownBy(() -> signer.solanaSignerForChain(chain, WalletRole.DEPLOYER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is a EVM wallet, not a SOLANA wallet");
        verify(storage, times(0)).loadRawKey("wallets/w.bin");
    }

    @Test
    @DisplayName("an Ed25519 wallet in a KMS signs through the custody, with the public key from its address")
    void ed25519InACloudKms() {
        Account account = new Account();
        OperatorWallet wallet = holder(WalletRole.DEPLOYER, OperatorWallet.WalletType.SOLANA,
                OperatorWallet.CustodyType.KMS);
        String ref = "projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1";
        when(wallet.getKeyReference()).thenReturn(ref);
        when(wallet.getAddress()).thenReturn(account.getPublicKey().toBase58());
        de.makibytes.registerwerk.crypto.api.SigningKey key = mock(de.makibytes.registerwerk.crypto.api.SigningKey.class);
        when(key.algorithm()).thenReturn(AlgorithmId.ED25519);
        when(key.sign(new byte[] {1, 2})).thenReturn(new byte[64]);
        when(custody.open("GCP_KMS", AlgorithmId.ED25519, ref)).thenReturn(key);

        ChainSigner kms = signer.solanaSignerForChain(chain, WalletRole.DEPLOYER);

        assertThat(kms.custody()).isEqualTo(OperatorWallet.CustodyType.KMS);
        assertThat(kms.publicKey()).isEqualTo(account.getPublicKey().toByteArray());
        assertThat(kms.sign(new byte[] {1, 2})).hasSize(64);
        verify(storage, times(0)).loadRawKey(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @DisplayName("a Starknet wallet outside a keystore is refused: no HSM or KMS implements the STARK curve")
    void unsupportedCustody() {
        holder(WalletRole.DEPLOYER, OperatorWallet.WalletType.STARKNET, OperatorWallet.CustodyType.KMS);

        assertThatThrownBy(() -> signer.starknetSignerForChain(chain, WalletRole.DEPLOYER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("KMS custody");
    }

    @Test
    @DisplayName("a role nobody holds fails closed for these chains too")
    void missingRole() {
        when(defaults.findByChainConfigIdAndRole(chain, WalletRole.TOKEN_AGENT)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> signer.solanaSignerForChain(chain, WalletRole.TOKEN_AGENT))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("TOKEN_AGENT");
    }
}
