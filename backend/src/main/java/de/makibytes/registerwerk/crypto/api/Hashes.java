package de.makibytes.registerwerk.crypto.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Digests whose algorithm is <em>fixed</em> by something outside the crypto policy: the key under which a hashed
 * token is looked up in a database column, a deduplication fingerprint, a hash that is part of a peer's wire format.
 * Changing the algorithm of such a value means migrating the stored rows or the peers, not flipping a setting, so it
 * deliberately does not follow {@link CryptoPolicy}.
 *
 * <p>It also carries the stored SHA-256 digests that are not yet tagged (documents, register statements, exports,
 * payout digests): they are written as bare hex and read as SHA-256, exactly as before. Moving those columns to tagged
 * {@link ContentDigest}s, written through {@link DigestService} with {@link CryptoPurpose#CONTENT_DIGEST}, is a data
 * migration that is still open ({@code docs/platform/crypto-agility.md}, "What this does not do"). This class exists so
 * that no module creates a {@link MessageDigest} itself and so that every fixed use is easy to find.
 */
public final class Hashes {

    private Hashes() {
    }

    public static byte[] sha256(byte[] data) {
        return digest("SHA-256").digest(data);
    }

    public static byte[] sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Lower-case hex, no prefix. */
    public static String sha256Hex(byte[] data) {
        return HexFormat.of().formatHex(sha256(data));
    }

    /** Lower-case hex of the UTF-8 bytes of {@code text}, no prefix. */
    public static String sha256Hex(String text) {
        return HexFormat.of().formatHex(sha256(text));
    }

    public static byte[] sha384(byte[] data) {
        return digest("SHA-384").digest(data);
    }

    /** SHA-256 over several parts in order, for fingerprints made of separate fields. */
    public static Sha256 sha256() {
        return new Sha256();
    }

    /** Incremental SHA-256. */
    public static final class Sha256 {

        private final MessageDigest digest = digest("SHA-256");

        private Sha256() {
        }

        public Sha256 update(byte[] data) {
            digest.update(data);
            return this;
        }

        public Sha256 update(String text) {
            digest.update(text.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        public Sha256 update(byte b) {
            digest.update(b);
            return this;
        }

        public String hex() {
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    private static MessageDigest digest(String name) {
        try {
            return MessageDigest.getInstance(name);
        } catch (NoSuchAlgorithmException e) {
            throw new CryptoException(name + " is not available", e);
        }
    }
}
