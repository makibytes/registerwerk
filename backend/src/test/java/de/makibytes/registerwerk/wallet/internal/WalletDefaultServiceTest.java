package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWallet.WalletType;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletChainDefault;
import de.makibytes.registerwerk.wallet.api.WalletChainDefaultRepository;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.events.WalletDefaultChangedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link WalletDefaultService}  — previously untested,
 * including the actor-identity and dual-control-approver threading
 * added to {@code setDefault} this phase.
 */
@ExtendWith(MockitoExtension.class)
class WalletDefaultServiceTest {

    @Mock private WalletChainDefaultRepository defaultRepository;
    @Mock private OperatorWalletRepository walletRepository;
    @Mock private ChainConfigRepository chainConfigRepository;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private WalletSigner walletSigner;
    @Mock private de.makibytes.registerwerk.wallet.api.CantonParties cantonParties;
    @Mock private de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities capabilities;
    @Mock private de.makibytes.registerwerk.wallet.api.WalletKeyRepository keyRepository;

    private WalletDefaultService service;
    private final WalletProperties properties = new WalletProperties();

    private final UUID actorId = UUID.randomUUID();

    @Mock private de.makibytes.registerwerk.wallet.api.SmartAccountInspector smartAccounts;

    @BeforeEach
    void setUp() {
        service = new WalletDefaultService(defaultRepository, walletRepository, chainConfigRepository,
                eventPublisher, walletSigner, cantonParties, properties, capabilities, keyRepository, smartAccounts);
        lenient().when(defaultRepository.save(any(WalletChainDefault.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(defaultRepository.findByChainConfigIdAndRole(any(), any())).thenReturn(Optional.empty());
    }

    private static ChainConfig chain(UUID id, ChainConfig.ChainType type) {
        ChainConfig c = new ChainConfig();
        ReflectionTestUtils.setField(c, "id", id);
        c.setChainType(type);
        return c;
    }

    private static OperatorWallet wallet(UUID id, WalletType type) {
        OperatorWallet w = new OperatorWallet();
        ReflectionTestUtils.setField(w, "id", id);
        w.setName("test-wallet");
        w.setType(type);
        return w;
    }

    private static WalletChainDefault holding(UUID chainId, WalletRole role, OperatorWallet wallet) {
        WalletChainDefault d = new WalletChainDefault();
        d.setChainConfigId(chainId);
        d.setRole(role);
        d.setWallet(wallet);
        return d;
    }

    @Test
    @DisplayName("setDefault rejects a wallet/chain type mismatch (EVM chain, Solana wallet)")
    void setDefault_rejectsTypeMismatch() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.SOLANA)));

        assertThatThrownBy(() -> service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("type mismatch");
    }

    @Test
    @DisplayName("without a role the wallet takes every role of an EVM chain but the voucher signer, and the event names them")
    void setDefault_withoutARoleTakesEveryAuthorityRole() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        UUID approverId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));

        List<WalletChainDefault> result = service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", approverId);

        assertThat(result).extracting(WalletChainDefault::getRole).containsExactlyInAnyOrder(
                WalletRole.DEPLOYER, WalletRole.TOKEN_ADMIN, WalletRole.TOKEN_AGENT, WalletRole.CLAIM_ISSUER,
                WalletRole.ECOSYSTEM_OPERATOR, WalletRole.GAS_PAYER);
        assertThat(result).allSatisfy(d -> assertThat(d.getWallet().getId()).isEqualTo(walletId));
        ArgumentCaptor<WalletDefaultChangedEvent> captor = ArgumentCaptor.forClass(WalletDefaultChangedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
        assertThat(captor.getValue().dualControlApproverId()).isEqualTo(approverId);
        assertThat(captor.getValue().chainConfigId()).isEqualTo(chainId);
        assertThat(captor.getValue().roles()).containsExactlyInAnyOrderElementsOf(
                result.stream().map(WalletChainDefault::getRole).toList());
        assertThat(captor.getValue().payload()).containsKey("roles");
    }

    @Test
    @DisplayName("a chain without claim roles (Starknet) gets only the roles it has")
    void setDefault_withoutARoleSkipsRolesTheChainLacks() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.STARKNET)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.STARKNET)));

        List<WalletChainDefault> result = service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", null);

        assertThat(result).extracting(WalletChainDefault::getRole).containsExactlyInAnyOrder(
                WalletRole.DEPLOYER, WalletRole.TOKEN_ADMIN, WalletRole.TOKEN_AGENT, WalletRole.GAS_PAYER);
    }

    @Test
    @DisplayName("one role can be handed to another wallet when the contracts do not bind it to the registry address")
    void setDefault_oneRoleNotBoundToTheRegistry() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));

        List<WalletChainDefault> result =
                service.setDefault(chainId, walletId, WalletRole.CLAIM_ISSUER, actorId, "REGISTRY_ADMIN", null);

        assertThat(result).extracting(WalletChainDefault::getRole).containsExactly(WalletRole.CLAIM_ISSUER);
    }

    @Test
    @DisplayName("deployer, token owner and token agent move together: the deployed contracts bind them to one address")
    void setDefault_registryBoundRolesCannotBeSplitByDefault() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));

        assertThatThrownBy(() -> service.setDefault(chainId, walletId, WalletRole.TOKEN_AGENT, actorId, "REGISTRY_ADMIN", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bound to one registry address");
        verify(defaultRepository, never()).save(any());
    }

    @Test
    @DisplayName("with registry-roles-may-differ a single registry role can be handed over")
    void setDefault_registryBoundRolesCanBeSplitWhenAllowed() {
        properties.setRegistryRolesMayDiffer(true);
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));

        List<WalletChainDefault> result =
                service.setDefault(chainId, walletId, WalletRole.TOKEN_AGENT, actorId, "REGISTRY_ADMIN", null);

        assertThat(result).extracting(WalletChainDefault::getRole).containsExactly(WalletRole.TOKEN_AGENT);
    }

    @Test
    @DisplayName("a role the chain does not have is refused")
    void setDefault_roleMustExistOnTheChain() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.STARKNET)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.STARKNET)));

        assertThatThrownBy(() -> service.setDefault(chainId, walletId, WalletRole.CLAIM_ISSUER, actorId, "REGISTRY_ADMIN", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not exist on");
    }

    @Test
    @DisplayName("setDefault evicts the signer cache for the previous holder of a role when it changes")
    void setDefault_evictsPreviousWalletFromSignerCache() {
        properties.setRegistryRolesMayDiffer(true);
        UUID chainId = UUID.randomUUID();
        UUID oldWalletId = UUID.randomUUID();
        UUID newWalletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(newWalletId)).thenReturn(Optional.of(wallet(newWalletId, WalletType.EVM)));
        when(defaultRepository.findByChainConfigIdAndRole(chainId, WalletRole.TOKEN_AGENT))
                .thenReturn(Optional.of(holding(chainId, WalletRole.TOKEN_AGENT, wallet(oldWalletId, WalletType.EVM))));

        service.setDefault(chainId, newWalletId, WalletRole.TOKEN_AGENT, actorId, "REGISTRY_ADMIN", null);

        verify(walletSigner).evict(oldWalletId);
    }

    @Test
    @DisplayName("setDefault does not evict the signer cache when the holder of the role is unchanged")
    void setDefault_doesNotEvictWhenWalletUnchanged() {
        properties.setRegistryRolesMayDiffer(true);
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));
        when(defaultRepository.findByChainConfigIdAndRole(chainId, WalletRole.TOKEN_AGENT))
                .thenReturn(Optional.of(holding(chainId, WalletRole.TOKEN_AGENT, wallet(walletId, WalletType.EVM))));

        service.setDefault(chainId, walletId, WalletRole.TOKEN_AGENT, actorId, "REGISTRY_ADMIN", null);

        verify(walletSigner, never()).evict(any());
    }

    @Test
    @DisplayName("autoPromoteIfFirstOfType fills only the roles that have no holder yet")
    void autoPromote_onlyForRolesWithoutAHolder() {
        UUID chainWithDefault = UUID.randomUUID();
        UUID chainWithoutDefault = UUID.randomUUID();
        OperatorWallet newWallet = wallet(UUID.randomUUID(), WalletType.EVM);
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.EVM))
                .thenReturn(List.of(chain(chainWithDefault, ChainConfig.ChainType.EVM),
                        chain(chainWithoutDefault, ChainConfig.ChainType.EVM)));
        for (WalletRole role : WalletRole.authorityRolesOn(ChainConfig.ChainType.EVM)) {
            when(defaultRepository.findByChainConfigIdAndRole(chainWithDefault, role))
                    .thenReturn(Optional.of(new WalletChainDefault()));
        }

        service.autoPromoteIfFirstOfType(newWallet);

        ArgumentCaptor<WalletChainDefault> captor = ArgumentCaptor.forClass(WalletChainDefault.class);
        verify(defaultRepository, org.mockito.Mockito.times(6)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(d -> assertThat(d.getChainConfigId()).isEqualTo(chainWithoutDefault));
        assertThat(captor.getAllValues()).extracting(WalletChainDefault::getRole)
                .containsExactlyInAnyOrderElementsOf(WalletRole.authorityRolesOn(ChainConfig.ChainType.EVM));
    }

    @Test
    @DisplayName("P4C-5: after bootstrap, a newly created wallet is NOT auto-promoted to default")
    void bootstrapDefault_noopOnceBootstrapCompleted() {
        when(walletRepository.bootstrapCompleted()).thenReturn(true);

        service.bootstrapDefaultIfFirstWalletEver(wallet(UUID.randomUUID(), WalletType.EVM));

        verify(defaultRepository, never()).save(any());
        verify(walletRepository, never()).markBootstrapCompleted();
    }

    @Test
    @DisplayName("P4C-5: the very first wallet ever is promoted and the bootstrap marker is set")
    void bootstrapDefault_firstWalletEverPromoted() {
        when(walletRepository.bootstrapCompleted()).thenReturn(false);
        UUID chainId = UUID.randomUUID();
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.EVM))
                .thenReturn(List.of(chain(chainId, ChainConfig.ChainType.EVM)));

        service.bootstrapDefaultIfFirstWalletEver(wallet(UUID.randomUUID(), WalletType.EVM));

        verify(walletRepository).markBootstrapCompleted();
        verify(defaultRepository, org.mockito.Mockito.times(6)).save(any(WalletChainDefault.class));
    }

    @Test
    @DisplayName("removeDefaultsForWallet deletes all defaults and evicts the signer cache")
    void removeDefaultsForWallet_deletesAndEvicts() {
        UUID walletId = UUID.randomUUID();
        WalletChainDefault d1 = new WalletChainDefault();
        when(defaultRepository.findByWallet_Id(walletId)).thenReturn(List.of(d1));

        service.removeDefaultsForWallet(walletId);

        verify(defaultRepository).deleteAll(List.of(d1));
        verify(walletSigner).evict(walletId);
    }

    @Test
    @DisplayName("removeDefaultsForWallet is a no-op when the wallet has no defaults")
    void removeDefaultsForWallet_noOpWhenNoneExist() {
        UUID walletId = UUID.randomUUID();
        when(defaultRepository.findByWallet_Id(walletId)).thenReturn(List.of());

        service.removeDefaultsForWallet(walletId);

        verify(defaultRepository, never()).deleteAll(any());
        verify(walletSigner, never()).evict(any());
    }

    @Test
    @DisplayName("a wallet that holds several roles on one chain lists the chain once")
    void findDefaultChainIds_listsEachChainOnce() {
        UUID walletId = UUID.randomUUID();
        UUID chainId = UUID.randomUUID();
        OperatorWallet w = wallet(walletId, WalletType.EVM);
        when(defaultRepository.findByWallet_Id(walletId)).thenReturn(List.of(
                holding(chainId, WalletRole.DEPLOYER, w), holding(chainId, WalletRole.TOKEN_ADMIN, w)));

        assertThat(service.findDefaultChainIds(walletId)).containsExactly(chainId);
    }

    @Test
    @DisplayName("a Canton party cannot become the default of a chain whose participant does not host it")
    void setDefault_refusesAPartyTheParticipantDoesNotHost() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        OperatorWallet party = wallet(walletId, WalletType.CANTON);
        party.setAddress("Registry::1220abc");
        when(chainConfigRepository.findById(chainId))
                .thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.CANTON)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(party));
        when(cantonParties.isHosted(chainId, "Registry::1220abc")).thenReturn(false);

        assertThatThrownBy(() -> service.setDefault(
                        chainId, walletId, null, actorId, "REGISTRY_ADMIN", UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not host");
        verify(defaultRepository, never()).save(any(WalletChainDefault.class));
    }

    @Test
    @DisplayName("the first default of a chain comes back with its chain, which the response names")
    void setDefault_firstDefaultCarriesTheChain() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        ChainConfig evm = chain(chainId, ChainConfig.ChainType.EVM);
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(evm));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));

        List<WalletChainDefault> saved = service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", UUID.randomUUID());

        assertThat(saved).allSatisfy(d -> {
            assertThat(d.getChainConfig()).isSameAs(evm);
            assertThat(d.getChainConfigId()).isEqualTo(chainId);
        });
    }

    private static de.makibytes.registerwerk.wallet.api.WalletKey primaryKey(String keyType) {
        var key = org.mockito.Mockito.mock(de.makibytes.registerwerk.wallet.api.WalletKey.class);
        when(key.getKeyType()).thenReturn(keyType);
        return key;
    }

    @Test
    @DisplayName("setDefault asks the capability registry about the wallet's account model and primary key algorithm")
    void setDefault_consultsTheCapabilityRegistry() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));
        var key = primaryKey("ecdsa-secp256k1");
        when(keyRepository.findByWalletIdAndRoleAndState(walletId,
                de.makibytes.registerwerk.wallet.api.WalletKey.Role.PRIMARY,
                de.makibytes.registerwerk.wallet.api.WalletKey.State.ACTIVE))
                .thenReturn(Optional.of(key));

        service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", null);

        verify(capabilities).requireActive(chainId, "EOA",
                de.makibytes.registerwerk.crypto.api.AlgorithmId.ECDSA_SECP256K1);
    }

    @Test
    @DisplayName("a scheme the chain does not allow keeps the wallet out of the defaults: nothing is saved")
    void setDefault_refusedByTheCapabilityRegistry() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));
        var key = primaryKey("ecdsa-secp256k1");
        when(keyRepository.findByWalletIdAndRoleAndState(any(), any(), any()))
                .thenReturn(Optional.of(key));
        org.mockito.Mockito.doThrow(new de.makibytes.registerwerk.shared.InvalidStateTransitionException("DISABLED"))
                .when(capabilities).requireActive(any(), any(), any());

        assertThatThrownBy(() -> service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", null))
                .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class);
        verify(defaultRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("a wallet without a key of ours (a Canton party) has no scheme to check")
    void setDefault_noPrimaryKeyNoCapabilityCheck() {
        UUID chainId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        when(chainConfigRepository.findById(chainId)).thenReturn(Optional.of(chain(chainId, ChainConfig.ChainType.EVM)));
        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet(walletId, WalletType.EVM)));
        when(keyRepository.findByWalletIdAndRoleAndState(any(), any(), any())).thenReturn(Optional.empty());

        service.setDefault(chainId, walletId, null, actorId, "REGISTRY_ADMIN", null);

        verify(capabilities, never()).requireActive(any(), any(), any());
    }
}
