package de.makibytes.registerwerk.wallet.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import de.makibytes.registerwerk.crypto.api.Aead;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.web3j.crypto.exception.CipherException;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Wallet;
import org.web3j.crypto.WalletFile;
import org.web3j.protocol.ObjectMapperFactory;
import org.web3j.utils.Numeric;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;

/**
 * Encrypted keystore I/O for operator wallets. Where the bytes live (filesystem or Postgres) is the
 * {@link KeystoreBlobStore}'s business; this class only ever handles encrypted content.
 *
 * <p>Every key is stored in one envelope: an AEAD (AES-256-GCM unless the crypto policy for {@code wallet-keystore}
 * says otherwise) under a random per-wallet data key, which is wrapped by the {@link KekProvider}. Format 3
 * records the AEAD and the KEK provider and version, and binds the keystore's type and path as AAD, so a keystore
 * file cannot be swapped for another wallet's or relabelled from {@code raw} to {@code evm}. Format 2 (no AAD,
 * AES-256-GCM only) is still read and is rewritten as format 3 by the KEK re-wrap job. {@code type} is {@code evm}
 * for secp256k1 keys and {@code raw} for the other chains' keys. Web3 Secret Storage v3 is only a user-facing
 * import and export format, with the user's own password. Keystores of earlier formats are refused at start-up
 * ({@code WalletKeystoreFormatCheck}).
 */
@Component
public class WalletStorage {

    private static final Logger log = LoggerFactory.getLogger(WalletStorage.class);

    private static final int  DEK_BYTES       = Aead.KEY_BYTES;  // 256-bit DEK
    /** AES-256-GCM, no AAD, no header: read, and upgraded by the re-wrap job. */
    private static final String VERSION_LEGACY = "2";
    /** Records the AEAD and KEK, binds type and path as AAD. */
    private static final String VERSION_CURRENT = "3";
    private static final String TYPE_EVM = "evm";
    private static final String TYPE_RAW = "raw";

    private static final SecureRandom RNG = new SecureRandom();
    private static final ObjectMapper MAPPER = ObjectMapperFactory.getObjectMapper();

    private final KekProvider kekProvider;
    private final KeystoreBlobStore blobStore;
    private final EnvelopeCipherFactory envelopes;

    @Autowired
    public WalletStorage(KekProvider kekProvider, KeystoreBlobStore blobStore, EnvelopeCipherFactory envelopes) {
        this.kekProvider = kekProvider;
        this.blobStore = blobStore;
        this.envelopes = envelopes;
        log.info("WalletStorage initialized with KekProvider={}, KeystoreBlobStore={}", kekProvider.name(), blobStore.name());
    }

    /** With the policy defaults (AES-256-GCM); for code built without a Spring context. */
    public WalletStorage(KekProvider kekProvider, KeystoreBlobStore blobStore) {
        this(kekProvider, blobStore, EnvelopeCipherFactory.defaults());
    }

    // ── EVM (secp256k1) ───────────────────────────────────────────────────────

    /** Stores an EVM key pair; returns the keystore's relative path. */
    public String storeEvm(UUID walletId, ECKeyPair ecKeyPair) {
        byte[] privateKey = Numeric.toBytesPadded(ecKeyPair.getPrivateKey(), 32);
        try {
            return store(walletId, TYPE_EVM, privateKey);
        } finally {
            java.util.Arrays.fill(privateKey, (byte) 0);
        }
    }

    public Credentials loadEvm(String relativePath) {
        byte[] privateKey = load(relativePath, TYPE_EVM);
        try {
            return Credentials.create(ECKeyPair.create(new java.math.BigInteger(1, privateKey)));
        } finally {
            java.util.Arrays.fill(privateKey, (byte) 0);
        }
    }

    /**
     * Imports an EVM keystore supplied by the operator (Web3 v3, with their password) into the at-rest
     * envelope.
     *
     * @return relative path of the stored file
     */
    public String importEvmKeystore(UUID walletId, String keystoreJson, String userPassword) {
        try {
            WalletFile userWf = MAPPER.readValue(keystoreJson, WalletFile.class);
            ECKeyPair pair = Wallet.decrypt(userPassword, userWf);
            return storeEvm(walletId, pair);
        } catch (CipherException e) {
            throw new WalletStorageException("Wrong password for the supplied EVM keystore", e);
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to import EVM keystore", e);
        }
    }

    /**
     * Imports a raw EVM private key (hex string).
     *
     * @param privateKeyHex 64-hex-char private key (with or without 0x prefix)
     * @return relative path of the stored file
     */
    public String importEvmRaw(UUID walletId, String privateKeyHex) {
        String hex = privateKeyHex.startsWith("0x") ? privateKeyHex.substring(2) : privateKeyHex;
        ECKeyPair pair = ECKeyPair.create(new java.math.BigInteger(hex, 16));
        return storeEvm(walletId, pair);
    }

    /**
     * Exports an EVM wallet as a Web3 Secret Storage v3 keystore (full scrypt) encrypted with the
     * operator-chosen {@code exportPassword}.
     *
     * @return keystore JSON string suitable for file download
     */
    public String exportEvmKeystore(String relativePath, String exportPassword) {
        try {
            Credentials credentials = loadEvm(relativePath);
            WalletFile exported = Wallet.createStandard(exportPassword, credentials.getEcKeyPair());
            return MAPPER.writeValueAsString(exported);
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to export EVM keystore from " + relativePath, e);
        }
    }

    /**
     * Returns the raw EVM private key hex string (0x-prefixed).
     * Caller is responsible for audit logging and access control.
     */
    public String exportEvmRaw(String relativePath) {
        Credentials credentials = loadEvm(relativePath);
        return "0x" + credentials.getEcKeyPair().getPrivateKey().toString(16);
    }

    // ── Other chains (raw key bytes) ─────────────────────────────────────────

    /** Stores another chain's secret key (Solana 64 bytes, Starknet scalar, Stellar seed). */
    public String storeRawKey(UUID walletId, byte[] secretKey) {
        return store(walletId, TYPE_RAW, secretKey);
    }

    public byte[] loadRawKey(String relativePath) {
        return load(relativePath, TYPE_RAW);
    }

    // ── The envelope ─────────────────────────────────────────────────────────

    private String store(UUID walletId, String type, byte[] secret) {
        String path = walletId + ".json";
        try {
            seal(path, type, secret);
            log.debug("Stored {} keystore: {}", type, path);
            return path;
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to store keystore for wallet " + walletId, e);
        }
    }

    /** Encrypts {@code secret} under a fresh data key and writes the current format to {@code path}. */
    private void seal(String path, String type, byte[] secret) throws Exception {
        byte[] dek = randomBytes(DEK_BYTES);
        try {
            AlgorithmId aead = envelopes.aead(CryptoPurpose.WALLET_KEYSTORE);
            byte[] wrappedDek = kekProvider.wrap(dek);
            byte[] iv = randomBytes(Aead.NONCE_BYTES);
            byte[] ciphertext = Aead.seal(aead, dek, iv, aad(path, type), secret);
            write(path, new Envelope(VERSION_CURRENT, type, aead, kekProvider.name(),
                    kekProvider.activeVersion().orElse(""), wrappedDek, iv, ciphertext));
        } finally {
            java.util.Arrays.fill(dek, (byte) 0);
        }
    }

    /** What the tag authenticates besides the secret: which kind of key this is and where it is stored. */
    private static byte[] aad(String path, String type) {
        return ("registerwerk/wallet-keystore/v3\n" + type + "\n" + path).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] load(String relativePath, String type) {
        Envelope envelope = read(relativePath);
        if (!type.equals(envelope.type())) {
            throw new WalletStorageException("Keystore " + relativePath + " holds a " + envelope.type()
                    + " key, not an " + type + " key", null);
        }
        byte[] dek = null;
        try {
            if (!Aead.supports(envelope.aead()) || !envelopes.accepts(CryptoPurpose.WALLET_KEYSTORE, envelope.aead())) {
                throw new WalletStorageException("Keystore " + relativePath + " is encrypted with "
                        + envelope.aead().id() + ", which the crypto policy no longer accepts for wallet keystores", null);
            }
            dek = kekProvider.unwrap(envelope.wrappedDek());
            byte[] aad = VERSION_CURRENT.equals(envelope.version()) ? aad(relativePath, type) : new byte[0];
            return Aead.open(envelope.aead(), dek, envelope.iv(), aad, envelope.ciphertext());
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to load keystore at " + relativePath, e);
        } finally {
            if (dek != null) {
                java.util.Arrays.fill(dek, (byte) 0);
            }
        }
    }

    private record Envelope(String version, String type, AlgorithmId aead, String kekProvider, String kekVersion,
                            byte[] wrappedDek, byte[] iv, byte[] ciphertext) {}

    private Envelope read(String relativePath) {
        try {
            Map<?, ?> json = MAPPER.readValue(
                    new String(blobStore.read(relativePath), StandardCharsets.UTF_8), Map.class);
            Object version = json.get("version");
            if (!(VERSION_LEGACY.equals(version) || VERSION_CURRENT.equals(version))
                    || !(TYPE_EVM.equals(json.get("type")) || TYPE_RAW.equals(json.get("type")))) {
                throw new LegacyKeystoreException(relativePath);
            }
            HexFormat hex = HexFormat.of();
            boolean current = VERSION_CURRENT.equals(version);
            AlgorithmId aead = current
                    ? AlgorithmId.byId((String) json.get("aead")).orElseThrow(() -> new WalletStorageException(
                            "Keystore " + relativePath + " names an unknown cipher '" + json.get("aead") + "'", null))
                    : AlgorithmId.AES_256_GCM;
            return new Envelope((String) version, (String) json.get("type"), aead,
                    current ? (String) json.get("kekProvider") : "", current ? (String) json.get("kekVersion") : "",
                    hex.parseHex((String) json.get("wrappedDek")), hex.parseHex((String) json.get("iv")),
                    hex.parseHex((String) json.get("ciphertext")));
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to read keystore at " + relativePath, e);
        }
    }

    private void write(String path, Envelope envelope) throws Exception {
        HexFormat hex = HexFormat.of();
        Map<String, String> json = new java.util.LinkedHashMap<>();
        json.put("version", envelope.version());
        json.put("type", envelope.type());
        if (VERSION_CURRENT.equals(envelope.version())) {
            json.put("aead", envelope.aead().id());
            json.put("kekProvider", envelope.kekProvider());
            json.put("kekVersion", envelope.kekVersion());
        }
        json.put("wrappedDek", hex.formatHex(envelope.wrappedDek()));
        json.put("iv", hex.formatHex(envelope.iv()));
        json.put("ciphertext", hex.formatHex(envelope.ciphertext()));
        blobStore.write(path, MAPPER.writeValueAsString(json).getBytes(StandardCharsets.UTF_8));
    }

    /** A keystore written in a format earlier versions used (Web3 v3, PBKDF2 or an untyped envelope). */
    public static class LegacyKeystoreException extends WalletStorageException {
        LegacyKeystoreException(String path) {
            super("Keystore " + path + " has a format this version no longer reads", null);
        }
    }

    // ── Delete ────────────────────────────────────────────────────────────────

    public void delete(String relativePath) {
        try {
            blobStore.delete(relativePath);
        } catch (Exception e) {
            log.warn("Failed to delete keystore blob {}: {}", relativePath, e.getMessage());
        }
    }

    // ── KEK rotation ──────────────────────────────────────────────────────────

    /**
     * Re-wraps a wallet's data key under the KEK version the {@link KekProvider} currently resolves to
     * (deliberate rotation, e.g. after a suspected KEK compromise - not a KMS's transparent key-version
     * rotation, whose ciphertext describes its own version). A format 2 keystore has no AAD and no header, so
     * it is read and written again as format 3 instead (the one case in which the key is decrypted here).
     */
    public void rewrapDek(String relativePath) {
        Envelope envelope = read(relativePath);
        try {
            if (VERSION_LEGACY.equals(envelope.version())) {
                byte[] secret = load(relativePath, envelope.type());
                try {
                    seal(relativePath, envelope.type(), secret);
                } finally {
                    java.util.Arrays.fill(secret, (byte) 0);
                }
                return;
            }
            write(relativePath, new Envelope(envelope.version(), envelope.type(), envelope.aead(),
                    kekProvider.name(), kekProvider.activeVersion().orElse(""),
                    kekProvider.rewrap(envelope.wrappedDek()), envelope.iv(), envelope.ciphertext()));
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to rotate KEK for keystore at " + relativePath, e);
        }
    }

    /** True for a keystore still in format 2 (no AAD recorded): the re-wrap job rewrites it as format 3. */
    public boolean needsFormatUpgrade(String relativePath) {
        return VERSION_LEGACY.equals(read(relativePath).version());
    }

    /** The wrapped (still encrypted) data key, for key-version attribution. Never plaintext key material. */
    public byte[] wrappedDekOf(String relativePath) {
        return read(relativePath).wrappedDek();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static byte[] randomBytes(int length) {
        byte[] b = new byte[length];
        RNG.nextBytes(b);
        return b;
    }

    public static class WalletStorageException extends RuntimeException {
        public WalletStorageException(String msg) { super(msg); }
        public WalletStorageException(String msg, Throwable cause) { super(msg, cause); }
    }
}
