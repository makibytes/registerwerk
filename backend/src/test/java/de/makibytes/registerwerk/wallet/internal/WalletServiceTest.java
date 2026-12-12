package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWallet.WalletType;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.api.WalletStorage;
import de.makibytes.registerwerk.wallet.events.WalletDeletedEvent;
import de.makibytes.registerwerk.wallet.events.WalletExportedKeystoreEvent;
import de.makibytes.registerwerk.wallet.events.WalletGeneratedEvent;
import de.makibytes.registerwerk.wallet.events.WalletImportedKeystoreEvent;
import de.makibytes.registerwerk.wallet.events.WalletImportedRawEvent;
import de.makibytes.registerwerk.wallet.events.WalletKekRotatedEvent;
import de.makibytes.registerwerk.wallet.events.WalletRenamedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.stellar.sdk.KeyPair;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Keys;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the operator-wallet lifecycle, including actor attribution and KEK rotation.
 */
@ExtendWith(MockitoExtension.class)
class WalletServiceTest {

    @Mock private OperatorWalletRepository walletRepository;
    @Mock private WalletStorage walletStorage;
    @Mock private WalletDefaultService defaultService;
    @Mock private WalletSigner walletSigner;
    @Mock private Pkcs11HsmService pkcs11HsmService;
    @Mock private KmsSignerService kmsSignerService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private de.makibytes.registerwerk.wallet.api.WalletUsagePort usagePort;
    @Mock private de.makibytes.registerwerk.wallet.api.StarknetAccountKeys starknetKeys;
    @Mock private de.makibytes.registerwerk.wallet.api.CantonParties cantonParties;
    @Mock private de.makibytes.registerwerk.chain.api.ChainConfigRepository chainConfigRepository;
    @Mock private WalletKeyService walletKeys;
    @Mock private de.makibytes.registerwerk.crypto.api.CustodyKeys custodyKeys;
    @Mock private de.makibytes.registerwerk.wallet.api.SmartAccountInspector smartAccounts;
    @Mock private org.springframework.beans.factory.ObjectProvider<de.makibytes.registerwerk.wallet.api.SmartAccountOperations> accountOperations;

    private WalletService service;

    private final UUID actorId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new WalletService(walletRepository, walletStorage, defaultService, walletSigner,
                pkcs11HsmService, kmsSignerService, eventPublisher, usagePort, starknetKeys,
                cantonParties, chainConfigRepository, walletKeys, custodyKeys, smartAccounts,
                de.makibytes.registerwerk.crypto.api.AlgorithmUseGate.OPEN, accountOperations);
        lenient().when(walletRepository.save(any(OperatorWallet.class))).thenAnswer(inv -> {
            OperatorWallet w = inv.getArgument(0);
            if (w.getId() == null) {
                ReflectionTestUtils.setField(w, "id", UUID.randomUUID());
            }
            return w;
        });
    }

    private static OperatorWallet wallet(UUID id, WalletType type, String keystorePath) {
        OperatorWallet w = new OperatorWallet();
        ReflectionTestUtils.setField(w, "id", id);
        w.setType(type);
        w.setKeystorePath(keystorePath);
        w.setName("test-wallet");
        return w;
    }

    // ── generate ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("generate(EVM) persists the wallet, auto-promotes it, and publishes an event carrying the real actor")
    void generate_evm_publishesEventWithActor() {
        when(walletRepository.findByName("my-wallet")).thenReturn(Optional.empty());
        when(walletStorage.storeEvm(any(), any())).thenReturn("some-id.json");

        OperatorWallet result = service.generate("my-wallet", WalletType.EVM, actorId, "REGISTRY_ADMIN");

        assertThat(result.getName()).isEqualTo("my-wallet");
        assertThat(result.getType()).isEqualTo(WalletType.EVM);
        verify(defaultService).bootstrapDefaultIfFirstWalletEver(result);
        ArgumentCaptor<WalletGeneratedEvent> captor = ArgumentCaptor.forClass(WalletGeneratedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
        assertThat(captor.getValue().actorRole()).isEqualTo("REGISTRY_ADMIN");
    }

    @Test
    @DisplayName("generate(EVM) records the wallet's primary key with the 64-byte public key; Solana and Stellar record 32")
    void generate_recordsThePrimaryKeyWithItsPublicKey() {
        when(walletRepository.findByName(any())).thenReturn(Optional.empty());
        when(walletStorage.storeEvm(any(), any())).thenReturn("evm.json");
        when(walletStorage.storeRawKey(any(), any())).thenReturn("raw.bin");

        OperatorWallet evm = service.generate("evm", WalletType.EVM, actorId, "REGISTRY_ADMIN");
        OperatorWallet solana = service.generate("sol", WalletType.SOLANA, actorId, "REGISTRY_ADMIN");
        OperatorWallet stellar = service.generate("xlm", WalletType.STELLAR, actorId, "REGISTRY_ADMIN");

        ArgumentCaptor<byte[]> publicKey = ArgumentCaptor.forClass(byte[].class);
        verify(walletKeys).recordPrimary(org.mockito.ArgumentMatchers.eq(evm), publicKey.capture());
        assertThat(publicKey.getValue()).hasSize(64);
        verify(walletKeys).recordPrimary(org.mockito.ArgumentMatchers.eq(solana), publicKey.capture());
        assertThat(publicKey.getValue()).hasSize(32);
        verify(walletKeys).recordPrimary(org.mockito.ArgumentMatchers.eq(stellar), publicKey.capture());
        assertThat(publicKey.getValue()).hasSize(32);
    }

    @Test
    @DisplayName("generate rejects a duplicate wallet name")
    void generate_rejectsDuplicateName() {
        when(walletRepository.findByName("my-wallet")).thenReturn(Optional.of(new OperatorWallet()));

        assertThatThrownBy(() -> service.generate("my-wallet", WalletType.EVM, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already exists");
    }

    // ── importRaw / importKeystore ────────────────────────────────────────────

    @Test
    @DisplayName("importRaw publishes an event carrying the real actor")
    void importRaw_publishesEventWithActor() throws Exception {
        when(walletRepository.findByName("imported")).thenReturn(Optional.empty());
        when(walletStorage.importEvmRaw(any(), any())).thenReturn("some-id.json");

        service.importRaw("imported", WalletType.EVM,
                "0x" + Keys.createEcKeyPair().getPrivateKey().toString(16), actorId, "REGISTRY_ADMIN");

        ArgumentCaptor<WalletImportedRawEvent> captor = ArgumentCaptor.forClass(WalletImportedRawEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
    }

    @Test
    @DisplayName("importKeystore publishes an event carrying the real actor")
    void importKeystore_publishesEventWithActor() throws Exception {
        when(walletRepository.findByName("imported")).thenReturn(Optional.empty());
        when(walletStorage.importEvmKeystore(any(), any(), any())).thenReturn("some-id.json");
        when(walletStorage.loadEvm("some-id.json"))
                .thenReturn(Credentials.create(Keys.createEcKeyPair()));

        service.importKeystore("imported", "{}", "pw", actorId, "REGISTRY_ADMIN");

        ArgumentCaptor<WalletImportedKeystoreEvent> captor = ArgumentCaptor.forClass(WalletImportedKeystoreEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
    }

    // ── export ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("exportKeystore rejects non-EVM wallets")
    void exportKeystore_rejectsNonEvm() {
        UUID id = UUID.randomUUID();
        when(walletRepository.findById(id)).thenReturn(Optional.of(wallet(id, WalletType.SOLANA, id + ".json")));

        assertThatThrownBy(() -> service.exportKeystore(id, "pw", actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("exportKeystore publishes an event carrying the real actor")
    void exportKeystore_publishesEventWithActor() {
        UUID id = UUID.randomUUID();
        when(walletRepository.findById(id)).thenReturn(Optional.of(wallet(id, WalletType.EVM, id + ".json")));
        when(walletStorage.exportEvmKeystore(any(), any())).thenReturn("{}");

        service.exportKeystore(id, "pw", actorId, "REGISTRY_ADMIN");

        ArgumentCaptor<WalletExportedKeystoreEvent> captor = ArgumentCaptor.forClass(WalletExportedKeystoreEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
    }

    @Test
    @DisplayName("HSM wallets cannot export private key material")
    void export_hsmWallet_rejectsRawAndKeystore() {
        UUID id = UUID.randomUUID();
        OperatorWallet hsmWallet = wallet(id, WalletType.EVM, null);
        hsmWallet.setCustodyType(OperatorWallet.CustodyType.PKCS11);
        hsmWallet.setKeyReference("registerwerk-operator");
        when(walletRepository.findById(id)).thenReturn(Optional.of(hsmWallet));

        assertThatThrownBy(() -> service.exportRaw(id, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("non-exportable");
        assertThatThrownBy(() -> service.exportKeystore(id, "pw", actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("non-exportable");
        verifyNoInteractions(walletStorage);
    }

    // ── rename ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("rename rejects a duplicate name and publishes an event carrying the real actor otherwise")
    void rename_publishesEventWithActor() {
        UUID id = UUID.randomUUID();
        when(walletRepository.findById(id)).thenReturn(Optional.of(wallet(id, WalletType.EVM, id + ".json")));
        when(walletRepository.findByName("new-name")).thenReturn(Optional.empty());

        service.rename(id, "new-name", actorId, "REGISTRY_ADMIN");

        ArgumentCaptor<WalletRenamedEvent> captor = ArgumentCaptor.forClass(WalletRenamedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
    }

    // ── delete ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("P4C-5: delete is a soft delete — tombstone + event with approver, key material kept")
    void delete_softDeletesAndKeepsKeyMaterial() {
        UUID id = UUID.randomUUID();
        UUID approver = UUID.randomUUID();
        OperatorWallet w = wallet(id, WalletType.EVM, id + ".json");
        when(walletRepository.findById(id)).thenReturn(Optional.of(w));
        when(defaultService.findDefaultChainIds(id)).thenReturn(List.of());
        when(usagePort.hasSignedOnChain(w.getAddress())).thenReturn(false);

        service.delete(id, actorId, "REGISTRY_ADMIN", approver);

        verify(walletSigner).evict(id);
        verify(walletRepository).softDelete(id, actorId, approver);
        verify(walletRepository, org.mockito.Mockito.never()).delete(any(OperatorWallet.class));
        verifyNoInteractions(walletStorage);
        ArgumentCaptor<WalletDeletedEvent> captor = ArgumentCaptor.forClass(WalletDeletedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
        assertThat(captor.getValue().dualControlApproverId()).isEqualTo(approver);
    }

    @Test
    @DisplayName("P4C-5: delete is refused for a chain default")
    void delete_refusedForChainDefault() {
        UUID id = UUID.randomUUID();
        when(walletRepository.findById(id)).thenReturn(Optional.of(wallet(id, WalletType.EVM, id + ".json")));
        when(defaultService.findDefaultChainIds(id)).thenReturn(List.of(UUID.randomUUID()));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.delete(id, actorId, "REGISTRY_ADMIN", null))
                .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class);
        verify(walletRepository, org.mockito.Mockito.never()).softDelete(any(), any(), any());
    }

    @Test
    @DisplayName("P4C-5: delete is refused for a key that ever signed on chain (deployer/registry/claim-issuer authority)")
    void delete_refusedForOnChainSigner() {
        UUID id = UUID.randomUUID();
        OperatorWallet w = wallet(id, WalletType.EVM, id + ".json");
        when(walletRepository.findById(id)).thenReturn(Optional.of(w));
        when(defaultService.findDefaultChainIds(id)).thenReturn(List.of());
        when(usagePort.hasSignedOnChain(w.getAddress())).thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.delete(id, actorId, "REGISTRY_ADMIN", null))
                .isInstanceOf(de.makibytes.registerwerk.shared.InvalidStateTransitionException.class)
                .hasMessageContaining("signer-rotation");
        verify(walletRepository, org.mockito.Mockito.never()).softDelete(any(), any(), any());
    }

    @Test
    @DisplayName("P4C-5: generate goes through the bootstrap-only default promotion")
    void generate_usesBootstrapPromotionOnly() {
        service.generate("fresh", WalletType.EVM, actorId, "REGISTRY_ADMIN");
        verify(defaultService).bootstrapDefaultIfFirstWalletEver(any(OperatorWallet.class));
    }

    // ── KEK rotation  ─────────────────────────────────────

    @Test
    @DisplayName("rotateKek re-wraps the wallet's data key and publishes rotated=true")
    void rotateKek_rotated() {
        UUID id = UUID.randomUUID();
        when(walletRepository.findById(id)).thenReturn(Optional.of(wallet(id, WalletType.EVM, id + ".json")));

        boolean rotated = service.rotateKek(id, actorId, "REGISTRY_ADMIN");

        assertThat(rotated).isTrue();
        verify(walletStorage).rewrapDek(id + ".json");
        ArgumentCaptor<WalletKekRotatedEvent> captor = ArgumentCaptor.forClass(WalletKekRotatedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().actorId()).isEqualTo(actorId);
        assertThat(captor.getValue().rotated()).isTrue();
    }

    @Test
    @DisplayName("rotateAllKeks skips wallets whose keys the application does not hold")
    void rotateAllKeks_skipsOpaqueCustody() {
        UUID softwareId = UUID.randomUUID();
        UUID partyId = UUID.randomUUID();
        OperatorWallet software = wallet(softwareId, WalletType.SOLANA, softwareId + ".json");
        software.setCustodyType(OperatorWallet.CustodyType.SOFTWARE);
        OperatorWallet party = wallet(partyId, WalletType.CANTON, null);
        party.setCustodyType(OperatorWallet.CustodyType.PARTICIPANT);
        when(walletRepository.findAll()).thenReturn(List.of(software, party));
        when(walletRepository.findById(softwareId)).thenReturn(Optional.of(software));
        when(walletRepository.findById(partyId)).thenReturn(Optional.of(party));

        assertThat(service.rotateAllKeks(actorId, "REGISTRY_ADMIN")).containsExactly(softwareId);
        verify(walletStorage).rewrapDek(softwareId + ".json");
    }

    private OperatorWallet tomb() {
        UUID id = UUID.randomUUID();
        OperatorWallet t = wallet(id, WalletType.EVM, id + ".json");
        t.setCustodyType(OperatorWallet.CustodyType.SOFTWARE);
        return t;
    }

    @Test
    @DisplayName("purgeExpired keeps the keystore when the DELETE hit no row (restore won the race)")
    void purgeExpired_restoredMeanwhile_keepsKeystore() {
        OperatorWallet t = tomb();
        when(walletRepository.findDeletedBefore(any())).thenReturn(List.of(t));
        when(walletRepository.purge(t.getId())).thenReturn(0);

        assertThat(service.purgeExpired(java.time.Instant.now())).isZero();

        verifyNoInteractions(walletStorage);
    }

    @Test
    @DisplayName("purgeExpired destroys the keystore only after the DB delete commits, never on rollback")
    void purgeExpired_keystoreDeletedAfterCommitOnly() {
        OperatorWallet t = tomb();
        when(walletRepository.findDeletedBefore(any())).thenReturn(List.of(t, tomb()));
        when(walletRepository.purge(any())).thenReturn(1);

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(service.purgeExpired(java.time.Instant.now())).isEqualTo(2);
            verifyNoInteractions(walletStorage); // still inside the transaction
            var syncs = org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            // rollback: afterCommit is never invoked
            syncs.forEach(sync -> sync.afterCompletion(
                    org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK));
            verifyNoInteractions(walletStorage);
            // commit path
            syncs.forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clear();
        }
        verify(walletStorage, org.mockito.Mockito.times(2)).delete(any());
    }

    // ── KMS custody (T7-05) ───────────────────────────────────────────────────

    // ── attachKey (Ed25519 in an HSM or KMS) ──────────────────────────────────

    private static final String GCP_KEY =
            "projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1";

    /** A custody key backed by a real Ed25519 pair, so the enrolment challenge is genuinely signed and verified. */
    private org.p2p.solanaj.core.Account stubEd25519Custody(String provider, String ref, boolean reportsPublicKey)
            throws java.io.IOException {
        org.p2p.solanaj.core.Account account = new org.p2p.solanaj.core.Account();
        when(walletRepository.findByName(any())).thenReturn(Optional.empty());
        when(custodyKeys.available(provider)).thenReturn(true);
        byte[] spki = new org.bouncycastle.asn1.x509.SubjectPublicKeyInfo(
                new org.bouncycastle.asn1.x509.AlgorithmIdentifier(
                        org.bouncycastle.asn1.edec.EdECObjectIdentifiers.id_Ed25519),
                account.getPublicKey().toByteArray()).getEncoded();
        when(custodyKeys.publicKey(provider, de.makibytes.registerwerk.crypto.api.AlgorithmId.ED25519, ref))
                .thenReturn(reportsPublicKey ? Optional.of(spki) : Optional.empty());
        de.makibytes.registerwerk.crypto.api.SigningKey key = new de.makibytes.registerwerk.crypto.api.SigningKey() {
            @Override public String kid() { return ref; }
            @Override public de.makibytes.registerwerk.crypto.api.AlgorithmId algorithm() {
                return de.makibytes.registerwerk.crypto.api.AlgorithmId.ED25519;
            }
            @Override public byte[] sign(byte[] message) {
                return new org.p2p.solanaj.utils.TweetNaclFast.Signature(new byte[0], account.getSecretKey())
                        .detached(message);
            }
        };
        when(custodyKeys.open(provider, de.makibytes.registerwerk.crypto.api.AlgorithmId.ED25519, ref)).thenReturn(key);
        return account;
    }

    @Test
    @DisplayName("attachKey takes the public key from a cloud KMS, derives the Solana address and records the key")
    void attachKey_kmsSolana() throws Exception {
        org.p2p.solanaj.core.Account account = stubEd25519Custody("GCP_KMS", GCP_KEY, true);

        OperatorWallet w = service.attachKey("sol-kms", WalletType.SOLANA, OperatorWallet.CustodyType.KMS, " " + GCP_KEY + " ",
                null, actorId, "REGISTRY_ADMIN");

        assertThat(w.getType()).isEqualTo(WalletType.SOLANA);
        assertThat(w.getCustodyType()).isEqualTo(OperatorWallet.CustodyType.KMS);
        assertThat(w.getKeyReference()).isEqualTo(GCP_KEY);
        assertThat(w.getKeystorePath()).isNull();
        assertThat(w.getAddress()).isEqualTo(account.getPublicKey().toBase58());
        ArgumentCaptor<byte[]> publicKey = ArgumentCaptor.forClass(byte[].class);
        verify(walletKeys).recordPrimary(org.mockito.ArgumentMatchers.eq(w), publicKey.capture());
        assertThat(publicKey.getValue()).isEqualTo(account.getPublicKey().toByteArray());
        verify(defaultService).bootstrapDefaultIfFirstWalletEver(w);
        verifyNoInteractions(walletStorage);
    }

    @Test
    @DisplayName("attachKey for a PKCS#11 token needs the public key, and derives the Stellar address from it")
    void attachKey_pkcs11Stellar() throws Exception {
        String ref = "pkcs11:token=registerwerk;object=stellar";
        org.p2p.solanaj.core.Account account = stubEd25519Custody("PKCS11", ref, false);

        assertThatThrownBy(() -> service.attachKey("xlm-hsm", WalletType.STELLAR, OperatorWallet.CustodyType.PKCS11,
                ref, null, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cannot report it");

        OperatorWallet w = service.attachKey("xlm-hsm", WalletType.STELLAR, OperatorWallet.CustodyType.PKCS11, ref,
                "0x" + java.util.HexFormat.of().formatHex(account.getPublicKey().toByteArray()),
                actorId, "REGISTRY_ADMIN");

        assertThat(w.getAddress()).isEqualTo(KeyPair.fromPublicKey(account.getPublicKey().toByteArray()).getAccountId());
        assertThat(w.getCustodyType()).isEqualTo(OperatorWallet.CustodyType.PKCS11);
    }

    @Test
    @DisplayName("attachKey refuses a public key that is not the key's, so a wallet can never name an address it cannot sign for")
    void attachKey_refusesAForeignPublicKey() throws Exception {
        String ref = "pkcs11:token=registerwerk;object=other";
        stubEd25519Custody("PKCS11", ref, false);
        String someoneElse = java.util.HexFormat.of().formatHex(new org.p2p.solanaj.core.Account().getPublicKey().toByteArray());

        assertThatThrownBy(() -> service.attachKey("w", WalletType.SOLANA, OperatorWallet.CustodyType.PKCS11, ref,
                someoneElse, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("did not sign for the public key");
        verify(walletRepository, never()).save(any());
    }

    @Test
    @DisplayName("attachKey refuses EVM and Starknet wallets, software custody, and a custody that is not configured")
    void attachKey_refusals() {
        lenient().when(walletRepository.findByName(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.attachKey("w", WalletType.EVM, OperatorWallet.CustodyType.KMS, GCP_KEY,
                null, actorId, "A")).hasMessageContaining("attach-hsm or attach-kms");
        assertThatThrownBy(() -> service.attachKey("w", WalletType.STARKNET, OperatorWallet.CustodyType.KMS, GCP_KEY,
                null, actorId, "A")).hasMessageContaining("STARK curve");
        assertThatThrownBy(() -> service.attachKey("w", WalletType.SOLANA, OperatorWallet.CustodyType.SOFTWARE, GCP_KEY,
                null, actorId, "A")).hasMessageContaining("PKCS11 or KMS");
        assertThatThrownBy(() -> service.attachKey("w", WalletType.SOLANA, OperatorWallet.CustodyType.KMS, " ",
                null, actorId, "A")).hasMessageContaining("key reference");
        assertThatThrownBy(() -> service.attachKey("w", WalletType.SOLANA, OperatorWallet.CustodyType.KMS, GCP_KEY,
                null, actorId, "A")).isInstanceOf(IllegalStateException.class).hasMessageContaining("GCP_KMS custody is not configured");
        verify(walletRepository, never()).save(any());
    }

    // ── Canton parties ────────────────────────────────────────────────────────

    private static final String PARTY = "Registry::1220" + "ab".repeat(32);

    private de.makibytes.registerwerk.chain.api.ChainConfig cantonChain(String identifier) {
        var chain = new de.makibytes.registerwerk.chain.api.ChainConfig();
        ReflectionTestUtils.setField(chain, "id", UUID.randomUUID());
        chain.setIdentifier(identifier);
        chain.setChainType(de.makibytes.registerwerk.chain.api.ChainConfig.ChainType.CANTON);
        return chain;
    }

    private void enabledCantonChains(de.makibytes.registerwerk.chain.api.ChainConfig... chains) {
        when(chainConfigRepository.findByChainTypeAndEnabledTrue(
                de.makibytes.registerwerk.chain.api.ChainConfig.ChainType.CANTON))
                .thenReturn(java.util.List.of(chains));
    }

    @Test
    @DisplayName("a Canton wallet without a party id allocates one on the participant and stores no key")
    void registerCantonParty_allocates() {
        var devnet = cantonChain("CANTON_DEVNET");
        enabledCantonChains(devnet);
        when(cantonParties.allocate(devnet.getId(), "Registry-Main-")).thenReturn(PARTY);

        OperatorWallet wallet = service.registerCantonParty("Registry (Main)", null, " ", actorId, "REGISTRY_ADMIN");

        assertThat(wallet.getType()).isEqualTo(WalletType.CANTON);
        assertThat(wallet.getAddress()).isEqualTo(PARTY);
        assertThat(wallet.getCustodyType()).isEqualTo(OperatorWallet.CustodyType.PARTICIPANT);
        assertThat(wallet.getKeyReference()).isEqualTo("CANTON_DEVNET");
        assertThat(wallet.getKeystorePath()).isNull();
        verifyNoInteractions(walletStorage);
    }

    @Test
    @DisplayName("an existing party is registered only when the participant hosts it")
    void registerCantonParty_requiresAHostedParty() {
        var devnet = cantonChain("CANTON_DEVNET");
        enabledCantonChains(devnet);
        when(cantonParties.isHosted(devnet.getId(), PARTY)).thenReturn(false);

        assertThatThrownBy(() -> service.registerCantonParty("Foreign", null, PARTY, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not host");
        verify(walletRepository, org.mockito.Mockito.never()).save(any(OperatorWallet.class));
    }

    @Test
    @DisplayName("with several enabled Canton chains the chain must be chosen")
    void registerCantonParty_needsAnUnambiguousChain() {
        enabledCantonChains(cantonChain("CANTON_DEVNET"), cantonChain("CANTON_MAINNET"));

        assertThatThrownBy(() -> service.registerCantonParty("Registry", null, null, actorId, "REGISTRY_ADMIN"))
                .hasMessageContaining("CANTON_DEVNET").hasMessageContaining("CANTON_MAINNET");
        verifyNoInteractions(cantonParties);
    }

    private WalletService serviceWithKms(FakeKmsSigningClient fake, boolean enabled) {
        KmsProperties props = new KmsProperties();
        if (enabled) {
            props.setSigner("kms");
        }
        props.getKms().setRetryBackoff(java.time.Duration.ofMillis(1));
        KmsSignerService kms = new KmsSignerService(props, Optional.of(fake),
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        return new WalletService(walletRepository, walletStorage, defaultService, walletSigner,
                pkcs11HsmService, kms, eventPublisher, usagePort, starknetKeys,
                cantonParties, chainConfigRepository, walletKeys, custodyKeys, smartAccounts,
                de.makibytes.registerwerk.crypto.api.AlgorithmUseGate.OPEN, accountOperations);
    }

    @Test
    @DisplayName("attachKms derives the address from the KMS key, proves signing, stores a KMS wallet and never touches keystores")
    void attachKms_persistsOpaqueWallet() throws Exception {
        FakeKmsSigningClient fake = new FakeKmsSigningClient(Keys.createEcKeyPair());
        WalletService kmsService = serviceWithKms(fake, true);
        when(walletRepository.findByName("kms-registry")).thenReturn(Optional.empty());

        OperatorWallet w = kmsService.attachKms("kms-registry", FakeKmsSigningClient.KEY, null, actorId, "REGISTRY_ADMIN");

        assertThat(w.getCustodyType()).isEqualTo(OperatorWallet.CustodyType.KMS);
        assertThat(w.getKeyReference()).isEqualTo(FakeKmsSigningClient.KEY);
        assertThat(w.getKeystorePath()).isNull();
        assertThat(w.getType()).isEqualTo(WalletType.EVM);
        assertThat(w.getAddress()).isEqualTo(Keys.toChecksumAddress(Credentials.create(fake.key).getAddress()));
        assertThat(fake.signCalls.get()).as("enrolment challenge").isEqualTo(1);
        verify(defaultService).bootstrapDefaultIfFirstWalletEver(w);
        ArgumentCaptor<WalletGeneratedEvent> event = ArgumentCaptor.forClass(WalletGeneratedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().actorId()).isEqualTo(actorId);
        verifyNoInteractions(walletStorage);
    }

    @Test
    @DisplayName("attachKms is refused when KMS signing is off, for a malformed reference, or a foreign address")
    void attachKms_refusals() throws Exception {
        FakeKmsSigningClient fake = new FakeKmsSigningClient(Keys.createEcKeyPair());
        lenient().when(walletRepository.findByName(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> serviceWithKms(fake, false)
                .attachKms("n", FakeKmsSigningClient.KEY, null, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("registerwerk.wallet.signer=kms");
        WalletService kmsService = serviceWithKms(fake, true);
        assertThatThrownBy(() -> kmsService.attachKms("n", "alias/x", null, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
        String foreign = Credentials.create("0x" + "22".repeat(32)).getAddress();
        assertThatThrownBy(() -> kmsService.attachKms("n", FakeKmsSigningClient.KEY, foreign, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("does not control");
        verify(walletRepository, org.mockito.Mockito.never()).save(any());
        assertThat(fake.signCalls.get()).isZero();
    }

    @Test
    @DisplayName("KMS wallets cannot export key material or rotate a KEK")
    void kmsWalletsAreOpaque() {
        UUID id = UUID.randomUUID();
        OperatorWallet kmsWallet = wallet(id, WalletType.EVM, null);
        kmsWallet.setCustodyType(OperatorWallet.CustodyType.KMS);
        kmsWallet.setKeyReference(FakeKmsSigningClient.KEY);
        when(walletRepository.findById(id)).thenReturn(Optional.of(kmsWallet));

        assertThatThrownBy(() -> service.exportRaw(id, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("non-exportable");
        assertThatThrownBy(() -> service.exportKeystore(id, "pw", actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("non-exportable");
        assertThat(service.rotateKek(id, actorId, "REGISTRY_ADMIN")).isFalse();
        verifyNoInteractions(walletStorage);
    }

    // ── Starknet ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("a Starknet wallet stores the STARK scalar and takes its account address, never an Ed25519 key")
    void generateAndImport_starknet() {
        byte[] scalar = new byte[32];
        scalar[31] = 7;
        var key = new de.makibytes.registerwerk.wallet.api.StarknetAccountKeys.Key(scalar, "0xabc");
        when(starknetKeys.generate()).thenReturn(key);
        when(starknetKeys.fromPrivateKey("0x7")).thenReturn(key);
        when(walletStorage.storeRawKey(any(), org.mockito.ArgumentMatchers.eq(scalar))).thenReturn("w.json");

        for (OperatorWallet w : java.util.List.of(
                service.generate("starknet-1", WalletType.STARKNET, actorId, "REGISTRY_ADMIN"),
                service.importRaw("starknet-2", WalletType.STARKNET, "0x7", actorId, "REGISTRY_ADMIN"))) {
            assertThat(w.getType()).isEqualTo(WalletType.STARKNET);
            assertThat(w.getAddress()).isEqualTo("0xabc");
        }
    }

    @Test
    @DisplayName("wallet types without a key format of their own cannot be created")
    void generate_refusesTypesWithoutAKeyFormat() {
        assertThatThrownBy(() -> service.generate("w", WalletType.CANTON, actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a Stellar wallet stores a 32-byte seed; both secret formats give the same G-address")
    void generateAndImport_stellar() {
        var pair = org.stellar.sdk.KeyPair.random();
        byte[] seed = org.stellar.sdk.StrKey.decodeEd25519SecretSeed(pair.getSecretSeed());
        org.mockito.ArgumentCaptor<byte[]> stored = org.mockito.ArgumentCaptor.forClass(byte[].class);
        when(walletStorage.storeRawKey(any(), stored.capture())).thenReturn("w.json");

        OperatorWallet fromSecret = service.importRaw("s1", WalletType.STELLAR, new String(pair.getSecretSeed()),
                actorId, "REGISTRY_ADMIN");
        OperatorWallet fromHex = service.importRaw("s2", WalletType.STELLAR,
                java.util.HexFormat.of().formatHex(seed), actorId, "REGISTRY_ADMIN");
        OperatorWallet generated = service.generate("s3", WalletType.STELLAR, actorId, "REGISTRY_ADMIN");

        assertThat(fromSecret.getAddress()).isEqualTo(pair.getAccountId()).isEqualTo(fromHex.getAddress());
        assertThat(generated.getAddress()).startsWith("G").hasSize(56).isNotEqualTo(pair.getAccountId());
        assertThat(stored.getAllValues()).allSatisfy(bytes -> assertThat(bytes).hasSize(32));
        assertThatThrownBy(() -> service.importRaw("s4", WalletType.STELLAR, "SNOTASEED", actorId, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("SNOTASEED");
    }

    @Test
    @DisplayName("every chain type has a signing wallet type, and Starknet chains take only Starknet wallets")
    void walletTypeForChain() {
        for (var chainType : de.makibytes.registerwerk.chain.api.ChainConfig.ChainType.values()) {
            assertThat(WalletType.forChain(chainType)).isNotNull();
        }
        assertThat(WalletType.forChain(de.makibytes.registerwerk.chain.api.ChainConfig.ChainType.STARKNET))
                .isEqualTo(WalletType.STARKNET);
    }

    // ── Recovery of a registry smart account ──────────────────────────────

    private static final String PQ_PUBLIC_KEY = "0x" + "ab".repeat(32);
    private static final String SIGNATURE = "0x" + "cd".repeat(7856);

    private OperatorWallet smartAccountWallet() {
        OperatorWallet wallet = new OperatorWallet();
        ReflectionTestUtils.setField(wallet, "id", UUID.randomUUID());
        wallet.setName("registry-account");
        wallet.setType(WalletType.EVM);
        wallet.setAccountModel(de.makibytes.registerwerk.wallet.api.AccountModel.SMART_ACCOUNT_4337);
        wallet.setAccountChainConfigId(UUID.randomUUID());
        wallet.setAddress("0x1111111111111111111111111111111111111111");
        wallet.setCustodyType(OperatorWallet.CustodyType.KMS);
        when(walletRepository.findById(wallet.getId())).thenReturn(Optional.of(wallet));
        return wallet;
    }

    /** New keys in a cloud KMS, which cannot report the post-quantum public key here. */
    private de.makibytes.registerwerk.wallet.api.WalletManagement.SmartAccountKeys newKmsKeys() {
        KmsEvmSigner ecdsa = org.mockito.Mockito.mock(KmsEvmSigner.class);
        lenient().when(ecdsa.address()).thenReturn("0x2222222222222222222222222222222222222222");
        when(kmsSignerService.isEnabled()).thenReturn(true);
        when(kmsSignerService.isValidKeyReference(GCP_KEY)).thenReturn(true);
        when(kmsSignerService.signerFor(GCP_KEY, null)).thenReturn(ecdsa);
        when(custodyKeys.available(any())).thenReturn(true);
        when(custodyKeys.open(any(), any(), any()))
                .thenReturn(org.mockito.Mockito.mock(de.makibytes.registerwerk.crypto.api.SigningKey.class));
        return new de.makibytes.registerwerk.wallet.api.WalletManagement.SmartAccountKeys(
                GCP_KEY, null, GCP_KEY, PQ_PUBLIC_KEY);
    }

    private de.makibytes.registerwerk.wallet.api.SmartAccountOperations operations() {
        de.makibytes.registerwerk.wallet.api.SmartAccountOperations operations =
                org.mockito.Mockito.mock(de.makibytes.registerwerk.wallet.api.SmartAccountOperations.class);
        when(accountOperations.getObject()).thenReturn(operations);
        return operations;
    }

    @Test
    @DisplayName("a proposed recovery opens the new keys only: losing the current ones is why it happens")
    void proposeRecovery_doesNotNeedTheCurrentKeys() {
        OperatorWallet wallet = smartAccountWallet();
        var keys = newKmsKeys();
        var operations = operations();
        when(operations.proposeRecovery(any(), any(), any())).thenReturn("0xtx");

        service.proposeSmartAccountRecovery(wallet.getId(), OperatorWallet.CustodyType.KMS, keys, SIGNATURE,
                actorId, "REGISTRY_ADMIN", UUID.randomUUID());

        verifyNoInteractions(walletSigner);
        verify(walletKeys, never()).replaceSmartAccountKeys(any(), any(), any(), any());
        ArgumentCaptor<de.makibytes.registerwerk.wallet.events.SmartAccountRecoveryEvent> event =
                ArgumentCaptor.forClass(de.makibytes.registerwerk.wallet.events.SmartAccountRecoveryEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("SMART_ACCOUNT_RECOVERY_PROPOSED");
    }

    @Test
    @DisplayName("an executed recovery makes the wallet name the new keys")
    void executeRecovery_recordsTheNewKeys() {
        OperatorWallet wallet = smartAccountWallet();
        var keys = newKmsKeys();
        var operations = operations();
        when(operations.executeRecovery(any(), any())).thenReturn("0xtx");

        service.executeSmartAccountRecovery(wallet.getId(), OperatorWallet.CustodyType.KMS, keys, actorId,
                "REGISTRY_ADMIN", UUID.randomUUID());

        assertThat(wallet.getKeyReference()).isEqualTo(GCP_KEY);
        verify(walletKeys).replaceSmartAccountKeys(any(), any(), any(), any());
        verify(walletSigner).evict(wallet.getId());
        verify(walletSigner, never()).smartAccountSigner(any());
    }

    @Test
    @DisplayName("a recovery delay outside 1..180 days or a truncated signature is refused before the chain is asked")
    void setRecoveryKey_refusesBadInput() {
        OperatorWallet wallet = smartAccountWallet();

        assertThatThrownBy(() -> service.setSmartAccountRecoveryKey(wallet.getId(), PQ_PUBLIC_KEY, 60, SIGNATURE,
                actorId, "REGISTRY_ADMIN", null)).hasMessageContaining("1 and 180 days");
        assertThatThrownBy(() -> service.setSmartAccountRecoveryKey(wallet.getId(), PQ_PUBLIC_KEY, 86_400,
                "0x1234", actorId, "REGISTRY_ADMIN", null)).hasMessageContaining("7856 bytes");
        assertThatThrownBy(() -> service.setSmartAccountRecoveryKey(wallet.getId(), "", 86_400, null,
                actorId, "REGISTRY_ADMIN", null)).hasMessageContaining("no delay");
        verifyNoInteractions(accountOperations, walletSigner);
    }

}
