package de.makibytes.registerwerk.wallet.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWallet.WalletType;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletKey;
import de.makibytes.registerwerk.wallet.api.WalletKeyRepository;
import de.makibytes.registerwerk.wallet.events.WalletKeyRegisteredEvent;
import de.makibytes.registerwerk.wallet.events.WalletKeyRetiredEvent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("WalletKeyService - the keys of an operator wallet")
class WalletKeyServiceTest {

    private final WalletKeyRepository keys = mock(WalletKeyRepository.class);
    private final OperatorWalletRepository wallets = mock(OperatorWalletRepository.class);
    private final CryptoPolicy policy = mock(CryptoPolicy.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final WalletKeyService service = new WalletKeyService(keys, wallets, policy, events);

    private final UUID actor = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();
    private final UUID walletId = UUID.randomUUID();

    @BeforeEach
    void stubs() {
        when(keys.save(any(WalletKey.class))).thenAnswer(inv -> {
            WalletKey k = inv.getArgument(0);
            if (k.getId() == null) {
                ReflectionTestUtils.setField(k, "id", UUID.randomUUID());
            }
            return k;
        });
        when(policy.state(any())).thenReturn(AlgorithmState.ACCEPTED);
    }

    private OperatorWallet wallet(WalletType type) {
        OperatorWallet w = new OperatorWallet();
        ReflectionTestUtils.setField(w, "id", walletId);
        w.setName("w");
        w.setType(type);
        w.setKeystorePath("wallets/w.json");
        when(wallets.findById(walletId)).thenReturn(Optional.of(w));
        return w;
    }

    @Test
    @DisplayName("the primary key of a new wallet mirrors its custody and names the algorithm its chain type uses")
    void recordsThePrimaryKey() {
        OperatorWallet w = wallet(WalletType.SOLANA);
        service.recordPrimary(w, new byte[] {1, 2, 3});

        ArgumentCaptor<WalletKey> saved = ArgumentCaptor.forClass(WalletKey.class);
        verify(keys).save(saved.capture());
        WalletKey key = saved.getValue();
        assertThat(key.getKeyType()).isEqualTo("ed25519");
        assertThat(key.getRole()).isEqualTo(WalletKey.Role.PRIMARY);
        assertThat(key.getCustody()).isEqualTo(WalletKey.Custody.SOFTWARE);
        assertThat(key.getKeyRef()).isEqualTo("wallets/w.json");
        assertThat(key.getPublicKey()).containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("each wallet type's primary algorithm; a Canton party has none of its own")
    void primaryAlgorithms() {
        assertThat(WalletKeyService.primaryAlgorithm(WalletType.EVM)).isEqualTo(AlgorithmId.ECDSA_SECP256K1);
        assertThat(WalletKeyService.primaryAlgorithm(WalletType.STARKNET)).isEqualTo(AlgorithmId.STARK_ECDSA);
        assertThat(WalletKeyService.primaryAlgorithm(WalletType.SOLANA)).isEqualTo(AlgorithmId.ED25519);
        assertThat(WalletKeyService.primaryAlgorithm(WalletType.STELLAR)).isEqualTo(AlgorithmId.ED25519);
        assertThat(WalletKeyService.primaryAlgorithm(WalletType.CANTON)).isNull();
        OperatorWallet party = wallet(WalletType.CANTON);
        service.recordPrimary(party, null);
        verify(keys, never()).save(any());
    }

    @Test
    @DisplayName("a recovery key held in a KMS is recorded by reference and audited without key material")
    void registersARecoveryKey() {
        wallet(WalletType.SOLANA);

        WalletKey key = service.register(walletId, "ml-dsa-65", WalletKey.Custody.KMS, " projects/p/keys/pq/1 ", null,
                WalletKey.Role.RECOVERY, actor, "REGISTRY_ADMIN", approver);

        assertThat(key.getKeyType()).isEqualTo("ml-dsa-65");
        assertThat(key.getKeyRef()).isEqualTo("projects/p/keys/pq/1");
        assertThat(key.getState()).isEqualTo(WalletKey.State.ACTIVE);
        ArgumentCaptor<WalletKeyRegisteredEvent> event = ArgumentCaptor.forClass(WalletKeyRegisteredEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().dualControlApproverId()).isEqualTo(approver);
        assertThat(event.getValue().payload()).containsEntry("keyType", "ml-dsa-65").containsEntry("role", "RECOVERY");
    }

    @Test
    @DisplayName("a key held elsewhere is identified by its public key, which is parsed from hex")
    void externalKeyNeedsAPublicKey() {
        wallet(WalletType.EVM);
        assertThatThrownBy(() -> service.register(walletId, "falcon-512", WalletKey.Custody.EXTERNAL, null, null,
                WalletKey.Role.RECOVERY, actor, "REGISTRY_ADMIN", approver))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("public key");

        WalletKey key = service.register(walletId, "falcon-512", WalletKey.Custody.EXTERNAL, null, "0xA1B2",
                WalletKey.Role.COSIGNER, actor, "REGISTRY_ADMIN", approver);
        assertThat(key.getPublicKey()).containsExactly((byte) 0xA1, (byte) 0xB2);

        assertThatThrownBy(() -> service.register(walletId, "falcon-512", WalletKey.Custody.EXTERNAL, null, "zz",
                WalletKey.Role.COSIGNER, actor, "REGISTRY_ADMIN", approver))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("hexadecimal");
    }

    @Test
    @DisplayName("refused: a primary key, software or participant custody, a non-signature or broken algorithm, a Canton party")
    void registrationRules() {
        wallet(WalletType.SOLANA);
        assertThatThrownBy(() -> service.register(walletId, "ml-dsa-65", WalletKey.Custody.KMS, "k", null,
                WalletKey.Role.PRIMARY, actor, "A", approver)).hasMessageContaining("primary key");
        assertThatThrownBy(() -> service.register(walletId, "ml-dsa-65", WalletKey.Custody.SOFTWARE, "k", null,
                WalletKey.Role.RECOVERY, actor, "A", approver)).hasMessageContaining("held in an HSM");
        assertThatThrownBy(() -> service.register(walletId, "ml-dsa-65", WalletKey.Custody.PKCS11, null, null,
                WalletKey.Role.RECOVERY, actor, "A", approver)).hasMessageContaining("key reference");
        assertThatThrownBy(() -> service.register(walletId, "sha256", WalletKey.Custody.KMS, "k", null,
                WalletKey.Role.RECOVERY, actor, "A", approver)).hasMessageContaining("not a signature algorithm");
        assertThatThrownBy(() -> service.register(walletId, "no-such", WalletKey.Custody.KMS, "k", null,
                WalletKey.Role.RECOVERY, actor, "A", approver)).hasMessageContaining("Unknown algorithm");
        when(policy.state(AlgorithmId.ED25519)).thenReturn(AlgorithmState.BROKEN);
        assertThatThrownBy(() -> service.register(walletId, "ed25519", WalletKey.Custody.KMS, "k", null,
                WalletKey.Role.RECOVERY, actor, "A", approver)).hasMessageContaining("broken");

        wallet(WalletType.CANTON);
        assertThatThrownBy(() -> service.register(walletId, "ml-dsa-65", WalletKey.Custody.KMS, "k", null,
                WalletKey.Role.RECOVERY, actor, "A", approver)).hasMessageContaining("participant");
        verify(keys, never()).save(any());
    }

    private WalletKey stored(WalletKey.Role role) {
        WalletKey k = new WalletKey();
        ReflectionTestUtils.setField(k, "id", UUID.randomUUID());
        k.setWalletId(walletId);
        k.setKeyType("ml-dsa-65");
        k.setCustody(WalletKey.Custody.KMS);
        k.setRole(role);
        when(keys.findById(k.getId())).thenReturn(Optional.of(k));
        return k;
    }

    @Test
    @DisplayName("a recorded key leaves service as retired or compromised, and a compromised key stays compromised")
    void retiresARecordedKey() {
        wallet(WalletType.EVM);
        WalletKey key = stored(WalletKey.Role.RECOVERY);

        WalletKey compromised = service.retire(walletId, key.getId(), true, actor, "REGISTRY_ADMIN", approver);

        assertThat(compromised.getState()).isEqualTo(WalletKey.State.COMPROMISED);
        assertThat(compromised.getRetiredAt()).isNotNull();
        ArgumentCaptor<WalletKeyRetiredEvent> event = ArgumentCaptor.forClass(WalletKeyRetiredEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().payload()).containsEntry("state", "COMPROMISED");
        assertThatThrownBy(() -> service.retire(walletId, key.getId(), false, actor, "REGISTRY_ADMIN", approver))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("stays compromised");
    }

    @Test
    @DisplayName("the primary key is never retired here, and a key of another wallet is not found")
    void retireGuards() {
        wallet(WalletType.EVM);
        WalletKey primary = stored(WalletKey.Role.PRIMARY);
        assertThatThrownBy(() -> service.retire(walletId, primary.getId(), false, actor, "A", approver))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("primary key");

        WalletKey foreign = stored(WalletKey.Role.RECOVERY);
        foreign.setWalletId(UUID.randomUUID());
        assertThatThrownBy(() -> service.retire(walletId, foreign.getId(), false, actor, "A", approver))
                .isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    @DisplayName("the algorithm state of a key is what the crypto policy says, so a broken algorithm shows on its keys")
    void stateFollowsThePolicy() {
        WalletKey key = stored(WalletKey.Role.PRIMARY);
        key.setKeyType("ecdsa-secp256k1");
        when(policy.state(AlgorithmId.ECDSA_SECP256K1)).thenReturn(AlgorithmState.DEPRECATED);
        assertThat(service.stateOf(key)).isEqualTo(AlgorithmState.DEPRECATED);
        key.setKeyType("unknown-scheme");
        assertThat(service.stateOf(key)).isNull();
    }

    @Test
    @DisplayName("keys of several wallets are fetched in one query and kept in creation order")
    void byWallet() {
        UUID other = UUID.randomUUID();
        WalletKey a = stored(WalletKey.Role.PRIMARY);
        WalletKey b = stored(WalletKey.Role.RECOVERY);
        b.setWalletId(other);
        when(keys.findByWalletIdIn(List.of(walletId, other))).thenReturn(List.of(a, b));

        assertThat(service.byWallet(List.of(walletId, other))).containsOnlyKeys(walletId, other);
        assertThat(service.byWallet(List.of())).isEmpty();
    }
}
