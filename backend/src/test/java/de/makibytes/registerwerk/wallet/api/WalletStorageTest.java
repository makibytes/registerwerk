package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.crypto.api.Aead;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipher;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for the DEK-wrap/unwrap envelope logic in {@link WalletStorage} — previously
 * entirely untested , including the highest-blast-radius code path in
 * the repo: the encrypted-at-rest storage of every operator signing key. A local
 * {@link StubKekProvider} stands in for a real KMS, matching the real interface contract
 * (fresh IV per {@code wrap()} call, so a rewrap always produces different ciphertext bytes
 * even though it unwraps to the identical plaintext DEK). {@link StubKeystoreBlobStore} stands
 * in for {@code FilesystemKeystoreBlobStore}/{@code PostgresKeystoreBlobStore} — this test
 * exercises WalletStorage's encryption logic, not either storage backend's I/O, which each
 * have their own coverage.
 */
class WalletStorageTest {

    private WalletStorage storage;
    private StubKekProvider kekProvider;
    private StubKeystoreBlobStore blobStore;

    @BeforeEach
    void setUp() {
        kekProvider = new StubKekProvider();
        blobStore = new StubKeystoreBlobStore();
        storage = new WalletStorage(kekProvider, blobStore);
    }

    // ── EVM round-trip ────────────────────────────────────────────────────────

    @Test
    @DisplayName("storeEvm/loadEvm round-trips the same key pair")
    void evmRoundTrip() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        UUID id = UUID.randomUUID();

        String relativePath = storage.storeEvm(id, pair);
        Credentials loaded = storage.loadEvm(relativePath);

        assertThat(loaded.getEcKeyPair().getPrivateKey()).isEqualTo(pair.getPrivateKey());
        String json = new String(blobStore.read(relativePath), StandardCharsets.UTF_8);
        assertThat(json).contains("\"version\":\"3\"", "\"type\":\"evm\"", "\"aead\":\"aes-256-gcm\"",
                        "\"kekProvider\":\"STUB_KEK\"", "wrappedDek")
                .doesNotContain(pair.getPrivateKey().toString(16));
    }

    @Test
    @DisplayName("a key of one kind is never loaded as the other")
    void kindsDoNotMix() throws Exception {
        String evm = storage.storeEvm(UUID.randomUUID(), Keys.createEcKeyPair());
        String raw = storage.storeRawKey(UUID.randomUUID(), new byte[32]);

        assertThatThrownBy(() -> storage.loadRawKey(evm)).hasMessageContaining("holds a evm key");
        assertThatThrownBy(() -> storage.loadEvm(raw)).hasMessageContaining("holds a raw key");
    }

    @Test
    @DisplayName("importEvmRaw stores a key derived from the given hex string")
    void importEvmRaw() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        String hex = "0x" + pair.getPrivateKey().toString(16);
        UUID id = UUID.randomUUID();

        String relativePath = storage.importEvmRaw(id, hex);
        Credentials loaded = storage.loadEvm(relativePath);

        assertThat(loaded.getEcKeyPair().getPrivateKey()).isEqualTo(pair.getPrivateKey());
    }

    @Test
    @DisplayName("importEvmKeystore decrypts the operator-supplied keystore then re-stores it under the master KEK")
    void importEvmKeystore() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        UUID originalId = UUID.randomUUID();
        String userPassword = "correct-horse-battery-staple";
        org.web3j.crypto.WalletFile userWf = org.web3j.crypto.Wallet.createLight(userPassword, pair);
        String keystoreJson = org.web3j.protocol.ObjectMapperFactory.getObjectMapper().writeValueAsString(userWf);

        UUID newId = UUID.randomUUID();
        String relativePath = storage.importEvmKeystore(newId, keystoreJson, userPassword);
        Credentials loaded = storage.loadEvm(relativePath);

        assertThat(loaded.getEcKeyPair().getPrivateKey()).isEqualTo(pair.getPrivateKey());
    }

    @Test
    @DisplayName("exportEvmKeystore re-encrypts under an operator-chosen password, independently decryptable")
    void exportEvmKeystore() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        UUID id = UUID.randomUUID();
        String relativePath = storage.storeEvm(id, pair);

        String exported = storage.exportEvmKeystore(relativePath, "export-password-123");
        org.web3j.crypto.WalletFile exportedWf =
                org.web3j.protocol.ObjectMapperFactory.getObjectMapper().readValue(exported, org.web3j.crypto.WalletFile.class);
        ECKeyPair decrypted = org.web3j.crypto.Wallet.decrypt("export-password-123", exportedWf);

        assertThat(decrypted.getPrivateKey()).isEqualTo(pair.getPrivateKey());
    }

    @Test
    @DisplayName("exportEvmRaw returns the 0x-prefixed private key hex")
    void exportEvmRaw() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        UUID id = UUID.randomUUID();
        String relativePath = storage.storeEvm(id, pair);

        String raw = storage.exportEvmRaw(relativePath);

        assertThat(raw).isEqualTo("0x" + pair.getPrivateKey().toString(16));
    }

    // ── Raw keys (Solana, Starknet, Stellar) ─────────────────────────────────

    @Test
    @DisplayName("storeRawKey/loadRawKey round-trips the same 64-byte secret key")
    void rawKeyRoundTrip() throws Exception {
        byte[] secretKey = new byte[64];
        new SecureRandom().nextBytes(secretKey);

        String relativePath = storage.storeRawKey(UUID.randomUUID(), secretKey);

        assertThat(storage.loadRawKey(relativePath)).isEqualTo(secretKey);
    }

    // ── Delete ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("delete removes the keystore blob")
    void delete() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        UUID id = UUID.randomUUID();
        String relativePath = storage.storeEvm(id, pair);
        assertThat(blobStore.exists(relativePath)).isTrue();

        storage.delete(relativePath);

        assertThat(blobStore.exists(relativePath)).isFalse();
    }

    // ── KEK rotation  ─────────────────────────────────────

    @Test
    @DisplayName("rewrapDek replaces the wrapped data key; both kinds of key still decrypt afterwards")
    void rewrapDek_rotatesAndPreservesDecryptability() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        String evm = storage.storeEvm(UUID.randomUUID(), pair);
        byte[] secretKey = new byte[64];
        new SecureRandom().nextBytes(secretKey);
        String raw = storage.storeRawKey(UUID.randomUUID(), secretKey);
        byte[] evmBefore = storage.wrappedDekOf(evm);
        byte[] rawBefore = storage.wrappedDekOf(raw);

        storage.rewrapDek(evm);
        storage.rewrapDek(raw);

        assertThat(storage.wrappedDekOf(evm)).isNotEqualTo(evmBefore);
        assertThat(storage.wrappedDekOf(raw)).isNotEqualTo(rawBefore);
        assertThat(storage.loadEvm(evm).getEcKeyPair().getPrivateKey()).isEqualTo(pair.getPrivateKey());
        assertThat(storage.loadRawKey(raw)).isEqualTo(secretKey);
    }

    @Test
    @DisplayName("the AAD binds the keystore to its path and its type: a copied or relabelled file does not open")
    void aadBindsPathAndType() throws Exception {
        String raw = storage.storeRawKey(UUID.randomUUID(), new byte[32]);
        String copy = UUID.randomUUID() + ".json";
        blobStore.write(copy, blobStore.read(raw));
        String relabelled = UUID.randomUUID() + ".json";
        blobStore.write(relabelled, new String(blobStore.read(raw), StandardCharsets.UTF_8)
                .replace("\"type\":\"raw\"", "\"type\":\"evm\"").getBytes(StandardCharsets.UTF_8));

        assertThat(storage.loadRawKey(raw)).hasSize(32);
        assertThatThrownBy(() -> storage.loadRawKey(copy)).isInstanceOf(WalletStorage.WalletStorageException.class);
        assertThatThrownBy(() -> storage.loadEvm(relabelled)).isInstanceOf(WalletStorage.WalletStorageException.class);
    }

    @Test
    @DisplayName("a format 2 keystore (no AAD) is still read, and the re-wrap job rewrites it as format 3")
    void legacyFormat2IsReadAndUpgraded() throws Exception {
        byte[] secret = new byte[64];
        new SecureRandom().nextBytes(secret);
        byte[] dek = new byte[32];
        new SecureRandom().nextBytes(dek);
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        byte[] ciphertext = Aead.seal(AlgorithmId.AES_256_GCM, dek, iv, new byte[0], secret);
        HexFormat hex = HexFormat.of();
        String path = UUID.randomUUID() + ".json";
        blobStore.write(path, ("{\"version\":\"2\",\"type\":\"raw\",\"wrappedDek\":\"" + hex.formatHex(kekProvider.wrap(dek))
                + "\",\"iv\":\"" + hex.formatHex(iv) + "\",\"ciphertext\":\"" + hex.formatHex(ciphertext) + "\"}")
                .getBytes(StandardCharsets.UTF_8));

        assertThat(storage.loadRawKey(path)).isEqualTo(secret);
        assertThat(storage.needsFormatUpgrade(path)).isTrue();

        storage.rewrapDek(path);

        assertThat(storage.needsFormatUpgrade(path)).isFalse();
        assertThat(new String(blobStore.read(path), StandardCharsets.UTF_8)).contains("\"version\":\"3\"");
        assertThat(storage.loadRawKey(path)).isEqualTo(secret);
    }

    @Test
    @DisplayName("the crypto policy chooses the cipher, the file records it, and a cipher the policy dropped is refused")
    void policyChoosesTheCipher() throws Exception {
        EnvelopeCipherFactory chacha = new EnvelopeCipherFactory() {
            @Override public EnvelopeCipher forSecrets(KeyWrapper kek) { return new EnvelopeCipher(kek); }
            @Override public AlgorithmId aead(CryptoPurpose purpose) { return AlgorithmId.CHACHA20_POLY1305; }
            @Override public boolean accepts(CryptoPurpose purpose, AlgorithmId algorithm) { return true; }
            @Override public EnvelopeCipher.Format writeFormat() { return EnvelopeCipher.Format.V2; }
        };
        WalletStorage chachaStorage = new WalletStorage(kekProvider, blobStore, chacha);
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        String path = chachaStorage.storeRawKey(UUID.randomUUID(), secret);

        assertThat(new String(blobStore.read(path), StandardCharsets.UTF_8)).contains("\"aead\":\"chacha20-poly1305\"");
        assertThat(chachaStorage.loadRawKey(path)).isEqualTo(secret);
        // an AES-only deployment (the default) does not accept it
        assertThatThrownBy(() -> storage.loadRawKey(path)).isInstanceOf(WalletStorage.WalletStorageException.class)
                .hasMessageContaining("chacha20-poly1305");
    }

    @Test
    @DisplayName("keystores of earlier formats are refused: Web3 v3, PBKDF2 (version 1) and untyped envelopes")
    void earlierFormatsAreRefused() throws Exception {
        ECKeyPair pair = Keys.createEcKeyPair();
        String web3 = org.web3j.protocol.ObjectMapperFactory.getObjectMapper()
                .writeValueAsString(org.web3j.crypto.Wallet.createLight("pw", pair));
        for (String legacy : new String[]{web3,
                "{\"version\":\"1\",\"type\":\"solana\",\"salt\":\"00\",\"iv\":\"00\",\"ciphertext\":\"00\"}",
                "{\"version\":\"2\",\"type\":\"solana\",\"wrappedDek\":\"00\",\"iv\":\"00\",\"ciphertext\":\"00\"}"}) {
            String path = UUID.randomUUID() + ".json";
            blobStore.write(path, legacy.getBytes(StandardCharsets.UTF_8));

            assertThatThrownBy(() -> storage.wrappedDekOf(path))
                    .isInstanceOf(WalletStorage.LegacyKeystoreException.class);
        }
    }

    /** Matches the real {@link de.makibytes.registerwerk.wallet.api.KekProvider} contract: a
     *  fresh random IV per {@code wrap()} call, default (unwrap-then-wrap) {@code rewrap()}. */
    private static final class StubKekProvider implements KekProvider {
        private final byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);

        public String name() { return "STUB_KEK"; }

        public byte[] wrap(byte[] plaintextDek) {
            try {
                byte[] iv = new byte[12];
                new SecureRandom().nextBytes(iv);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Arrays.copyOf(key, 32), "AES"),
                        new GCMParameterSpec(128, iv));
                byte[] ciphertext = c.doFinal(plaintextDek);
                return ByteBuffer.allocate(iv.length + ciphertext.length).put(iv).put(ciphertext).array();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        public byte[] unwrap(byte[] wrappedDek) {
            try {
                ByteBuffer buf = ByteBuffer.wrap(wrappedDek);
                byte[] iv = new byte[12];
                buf.get(iv);
                byte[] ciphertext = new byte[buf.remaining()];
                buf.get(ciphertext);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(Arrays.copyOf(key, 32), "AES"),
                        new GCMParameterSpec(128, iv));
                return c.doFinal(ciphertext);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** In-memory {@link KeystoreBlobStore} test double — isolates these tests from any
     *  particular storage backend's I/O. */
    private static final class StubKeystoreBlobStore implements KeystoreBlobStore {
        private final Map<String, byte[]> blobs = new HashMap<>();

        public String name() { return "STUB"; }

        public void write(String relativePath, byte[] content) { blobs.put(relativePath, content); }

        public byte[] read(String relativePath) {
            byte[] content = blobs.get(relativePath);
            if (content == null) throw new WalletStorage.WalletStorageException("No blob at " + relativePath);
            return content;
        }

        public boolean exists(String relativePath) { return blobs.containsKey(relativePath); }

        public void delete(String relativePath) { blobs.remove(relativePath); }
    }
}
