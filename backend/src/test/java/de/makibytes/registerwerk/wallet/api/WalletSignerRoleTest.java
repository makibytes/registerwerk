package de.makibytes.registerwerk.wallet.api;

import static de.makibytes.registerwerk.wallet.api.SignerAssertions.assertSignsThrough;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.makibytes.registerwerk.wallet.internal.KmsEvmSigner;
import de.makibytes.registerwerk.wallet.internal.KmsSignerService;
import de.makibytes.registerwerk.wallet.internal.Pkcs11HsmService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WalletSigner - a signer is asked for by role, and a role nobody holds fails closed")
class WalletSignerRoleTest {

    private static final String KEY = "projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1";
    private static final String OTHER_KEY = "projects/p/locations/l/keyRings/r/cryptoKeys/o/cryptoKeyVersions/1";
    private static final String AGENT = "0x" + "ab".repeat(20);
    private static final String CLAIMS = "0x" + "cd".repeat(20);

    private final WalletChainDefaultRepository defaults = mock(WalletChainDefaultRepository.class);
    private final OperatorWalletRepository wallets = mock(OperatorWalletRepository.class);
    private final KmsSignerService kms = mock(KmsSignerService.class);
    private final WalletSigner signer =
            new WalletSigner(defaults, wallets, mock(WalletStorage.class), mock(Pkcs11HsmService.class), kms, mock(StarknetAccountKeys.class),
            mock(de.makibytes.registerwerk.crypto.api.CustodyKeys.class),
            de.makibytes.registerwerk.crypto.api.AlgorithmUseGate.OPEN,
            mock(de.makibytes.registerwerk.wallet.api.WalletKeyRepository.class));

    private final UUID chain = UUID.randomUUID();

    private WalletChainDefault holding(WalletRole role, String key, String address, KmsEvmSigner kmsSigner) {
        UUID walletId = UUID.randomUUID();
        OperatorWallet wallet = mock(OperatorWallet.class);
        when(wallet.getId()).thenReturn(walletId);
        when(wallet.getName()).thenReturn(role.name().toLowerCase());
        when(wallet.getCustodyType()).thenReturn(OperatorWallet.CustodyType.KMS);
        when(wallet.getKeyReference()).thenReturn(key);
        when(wallet.getAddress()).thenReturn(address);
        when(wallets.findById(walletId)).thenReturn(Optional.of(wallet));
        when(kms.signerFor(key, address)).thenReturn(kmsSigner);
        WalletChainDefault def = mock(WalletChainDefault.class);
        when(def.getWallet()).thenReturn(wallet);
        when(def.getRole()).thenReturn(role);
        when(defaults.findByChainConfigIdAndRole(chain, role)).thenReturn(Optional.of(def));
        return def;
    }

    @Test
    @DisplayName("each role resolves to the wallet that holds it, not to another role's wallet")
    void rolesResolveSeparately() {
        KmsEvmSigner agent = mock(KmsEvmSigner.class);
        KmsEvmSigner claims = mock(KmsEvmSigner.class);
        holding(WalletRole.TOKEN_AGENT, KEY, AGENT, agent);
        holding(WalletRole.CLAIM_ISSUER, OTHER_KEY, CLAIMS, claims);

        assertSignsThrough(signer.evmSignerForChain(chain, WalletRole.TOKEN_AGENT), agent);
        assertSignsThrough(signer.evmSignerForChain(chain, WalletRole.CLAIM_ISSUER), claims);
    }

    @Test
    @DisplayName("a role nobody holds on the chain fails with the role named, and never borrows another role's key")
    void missingRoleFailsClosed() {
        holding(WalletRole.TOKEN_AGENT, KEY, AGENT, mock(KmsEvmSigner.class));
        when(defaults.findByChainConfigIdAndRole(chain, WalletRole.DEPLOYER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> signer.evmSignerForChain(chain, WalletRole.DEPLOYER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEPLOYER");
    }

    @Test
    @DisplayName("evmSignerForChainIfSet is empty for a role nobody holds and the signer for one somebody does")
    void ifSet() {
        KmsEvmSigner voucher = mock(KmsEvmSigner.class);
        holding(WalletRole.PAYMASTER_VOUCHER, KEY, AGENT, voucher);
        when(defaults.findByChainConfigIdAndRole(chain, WalletRole.GAS_PAYER)).thenReturn(Optional.empty());

        assertThat(signer.evmSignerForChainIfSet(chain, WalletRole.PAYMASTER_VOUCHER))
                .hasValueSatisfying(handedOut -> assertSignsThrough(handedOut, voucher));
        assertThat(signer.evmSignerForChainIfSet(chain, WalletRole.GAS_PAYER)).isEmpty();
    }

    @Test
    @DisplayName("evmSignerForAddress finds the sender of an earlier transaction among the holders of any role")
    void bySenderAddress() {
        KmsEvmSigner agent = mock(KmsEvmSigner.class);
        KmsEvmSigner claims = mock(KmsEvmSigner.class);
        WalletChainDefault agentDefault = holding(WalletRole.TOKEN_AGENT, KEY, AGENT, agent);
        WalletChainDefault claimDefault = holding(WalletRole.CLAIM_ISSUER, OTHER_KEY, CLAIMS, claims);
        when(defaults.findByChainConfigId(chain)).thenReturn(List.of(agentDefault, claimDefault));

        assertSignsThrough(signer.evmSignerForAddress(chain, CLAIMS.toUpperCase().replace("0X", "0x")), claims);
        assertThatThrownBy(() -> signer.evmSignerForAddress(chain, "0x" + "ee".repeat(20)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has the address");
    }

    @Test
    @DisplayName("the any-chain lookup takes the first EVM chain that has the role")
    void anyEvm() {
        KmsEvmSigner claims = mock(KmsEvmSigner.class);
        WalletChainDefault claimDefault = holding(WalletRole.CLAIM_ISSUER, OTHER_KEY, CLAIMS, claims);
        when(defaults.findEvmDefaults(WalletRole.CLAIM_ISSUER)).thenReturn(List.of(claimDefault));
        when(defaults.findEvmDefaults(WalletRole.TOKEN_ADMIN)).thenReturn(List.of());

        assertSignsThrough(signer.evmSignerForAnyEvm(WalletRole.CLAIM_ISSUER), claims);
        assertThatThrownBy(() -> signer.evmSignerForAnyEvm(WalletRole.TOKEN_ADMIN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TOKEN_ADMIN");
    }
}
