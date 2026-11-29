package de.makibytes.registerwerk.wallet.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.web3j.crypto.exception.CipherException;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Wallet;
import org.web3j.crypto.WalletFile;
import org.web3j.protocol.ObjectMapperFactory;
import org.web3j.utils.Numeric;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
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
 * <p>Every key is stored in one envelope: AES-256-GCM under a random per-wallet data key, which is wrapped by
 * the {@link KekProvider} (envelope version 2, {@code type} {@code evm} for secp256k1 keys and {@code raw}
 * for the other chains' keys). Web3 Secret Storage v3 is only a user-facing import and export format, with
 * the user's own password. Keystores of earlier formats are refused at start-up
 * ({@code WalletKeystoreFormatCheck}).
 */
@Component
public class WalletStorage {

    private static final Logger log = LoggerFactory.getLogger(WalletStorage.class);

    private static final int  GCM_IV_LENGTH   = 12;  // bytes
    private static final int  GCM_TAG_LENGTH  = 128; // bits
    private static final int  DEK_BYTES       = 32;  // 256-bit DEK
    private static final String ENVELOPE_VERSION = "2";
    private static final String TYPE_EVM = "evm";
    private static final String TYPE_RAW = "raw";

    private static final SecureRandom RNG = new SecureRandom();
    private static final ObjectMapper MAPPER = ObjectMapperFactory.getObjectMapper();

    private final KekProvider kekProvider;
    private final KeystoreBlobStore blobStore;

    public WalletStorage(KekProvider kekProvider, KeystoreBlobStore blobStore) {
        this.kekProvider = kekProvider;
        this.blobStore = blobStore;
        log.info("WalletStorage initialized with KekProvider={}, KeystoreBlobStore={}", kekProvider.name(), blobStore.name());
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
        byte[] dek = randomBytes(DEK_BYTES);
        try {
            byte[] wrappedDek = kekProvider.wrap(dek);
            byte[] iv = randomBytes(GCM_IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dek, "AES"), new GCMParameterSpec(GCM_TAG_LENGTH, iv));
            byte[] ciphertext = cipher.doFinal(secret);

            String path = walletId + ".json";
            write(path, new Envelope(ENVELOPE_VERSION, type, wrappedDek, iv, ciphertext));
            log.debug("Stored {} keystore: {}", type, path);
            return path;
        } catch (WalletStorageException e) {
            throw e;
        } catch (Exception e) {
            throw new WalletStorageException("Failed to store keystore for wallet " + walletId, e);
        } finally {
            java.util.Arrays.fill(dek, (byte) 0);
        }
    }

    private byte[] load(String relativePath, String type) {
        Envelope envelope = read(relativePath);
        if (!type.equals(envelope.type())) {
            throw new WalletStorageException("Keystore " + relativePath + " holds a " + envelope.type()
                    + " key, not an " + type + " key", null);
        }
        byte[] dek = null;
        try {
            dek = kekProvider.unwrap(envelope.wrappedDek());
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(dek, "AES"),
                    new GCMParameterSpec(GCM_TAG_LENGTH, envelope.iv()));
            return cipher.doFinal(envelope.ciphertext());
        } catch (Exception e) {
            throw new WalletStorageException("Failed to load keystore at " + relativePath, e);
        } finally {
            if (dek != null) {
                java.util.Arrays.fill(dek, (byte) 0);
            }
        }
    }

    private record Envelope(String version, String type, byte[] wrappedDek, byte[] iv, byte[] ciphertext) {}

    private Envelope read(String relativePath) {
        try {
            Map<?, ?> json = MAPPER.readValue(
                    new String(blobStore.read(relativePath), StandardCharsets.UTF_8), Map.class);
            if (!ENVELOPE_VERSION.equals(json.get("version"))
                    || !(TYPE_EVM.equals(json.get("type")) || TYPE_RAW.equals(json.get("type")))) {
                throw new LegacyKeystoreException(relativePath);
            }
            HexFormat hex = HexFormat.of();
            return new Envelope(ENVELOPE_VERSION, (String) json.get("type"),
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
        Map<String, String> json = Map.of(
                "version", envelope.version(),
                "type", envelope.type(),
                "wrappedDek", hex.formatHex(envelope.wrappedDek()),
                "iv", hex.formatHex(envelope.iv()),
                "ciphertext", hex.formatHex(envelope.ciphertext()));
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
     * (deliberate rotation, e.g. after a suspected KEK compromise — not a KMS's transparent key-version
     * rotation, whose ciphertext describes its own version).
     */
    public void rewrapDek(String relativePath) {
        Envelope envelope = read(relativePath);
        try {
            write(relativePath, new Envelope(envelope.version(), envelope.type(),
                    kekProvider.rewrap(envelope.wrappedDek()), envelope.iv(), envelope.ciphertext()));
        } catch (Exception e) {
            throw new WalletStorageException("Failed to rotate KEK for keystore at " + relativePath, e);
        }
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
