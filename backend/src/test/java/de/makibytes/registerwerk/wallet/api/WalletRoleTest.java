package de.makibytes.registerwerk.wallet.api;

import static org.assertj.core.api.Assertions.assertThat;

import de.makibytes.registerwerk.chain.api.ChainConfig.ChainType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WalletRole - which roles a chain has and which the contracts bind together")
class WalletRoleTest {

    @Test
    @DisplayName("an EVM chain has all roles; the claim, ecosystem and voucher roles exist on no other chain type")
    void evmOnlyRoles() {
        for (ChainType type : ChainType.values()) {
            boolean evm = type == ChainType.EVM;
            assertThat(WalletRole.CLAIM_ISSUER.appliesTo(type)).isEqualTo(evm);
            assertThat(WalletRole.ECOSYSTEM_OPERATOR.appliesTo(type)).isEqualTo(evm);
            assertThat(WalletRole.PAYMASTER_VOUCHER.appliesTo(type)).isEqualTo(evm);
            assertThat(WalletRole.DEPLOYER.appliesTo(type)).isTrue();
            assertThat(WalletRole.TOKEN_ADMIN.appliesTo(type)).isTrue();
            assertThat(WalletRole.TOKEN_AGENT.appliesTo(type)).isTrue();
            assertThat(WalletRole.GAS_PAYER.appliesTo(type)).isTrue();
        }
    }

    @Test
    @DisplayName("the roles one wallet takes over never include the voucher signer, whose key is kept apart on purpose")
    void authorityRolesExcludeTheVoucherSigner() {
        for (ChainType type : ChainType.values()) {
            assertThat(WalletRole.authorityRolesOn(type)).doesNotContain(WalletRole.PAYMASTER_VOUCHER)
                    .allMatch(role -> role.appliesTo(type));
        }
        assertThat(WalletRole.authorityRolesOn(ChainType.EVM)).hasSize(6);
        assertThat(WalletRole.authorityRolesOn(ChainType.SOLANA)).containsExactlyInAnyOrder(
                WalletRole.DEPLOYER, WalletRole.TOKEN_ADMIN, WalletRole.TOKEN_AGENT, WalletRole.GAS_PAYER);
    }

    @Test
    @DisplayName("the factory, the token owner and the agent are the roles the deployed contracts bind to one address")
    void registryBoundRoles() {
        assertThat(WalletRole.REGISTRY_BOUND).containsExactlyInAnyOrder(
                WalletRole.DEPLOYER, WalletRole.TOKEN_ADMIN, WalletRole.TOKEN_AGENT);
    }

    @Test
    @DisplayName("every wallet type has the account model it is created with")
    void nativeAccountModels() {
        for (OperatorWallet.WalletType type : OperatorWallet.WalletType.values()) {
            assertThat(AccountModel.nativeFor(type).walletType()).isEqualTo(type);
        }
    }
}
