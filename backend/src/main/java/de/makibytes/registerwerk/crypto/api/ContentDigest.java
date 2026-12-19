package de.makibytes.registerwerk.crypto.api;

import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A digest that names its algorithm: {@code sha384:<hex>}. Stored this way, a digest can be checked years later without
 * guessing, and the hash function can change without a flag day. Bare hex written before this type existed was always
 * SHA-256 and is read as that ({@link #parse} reports it through {@link #legacyFormat()}).
 */
public record ContentDigest(AlgorithmId algorithm, byte[] value, boolean legacyFormat) {

    private static final Pattern LEGACY_SHA256 = Pattern.compile("(?:0x)?[0-9a-fA-F]{64}");

    public ContentDigest {
        if (algorithm.kind() != AlgorithmId.Kind.DIGEST) {
            throw new IllegalArgumentException(algorithm + " is not a digest algorithm");
        }
        value = value.clone();
    }

    public ContentDigest(AlgorithmId algorithm, byte[] value) {
        this(algorithm, value, false);
    }

    @Override
    public byte[] value() {
        return value.clone();
    }

    /** {@code <algorithm-id>:<lower-case hex>}. */
    public String format() {
        return algorithm.id() + ":" + HexFormat.of().formatHex(value);
    }

    public String hex() {
        return HexFormat.of().formatHex(value);
    }

    /** Reads a stored digest: {@code sha384:ab12…}, or the legacy bare / {@code 0x} SHA-256 hex. */
    public static Optional<ContentDigest> parse(String stored) {
        if (stored == null || stored.isBlank()) {
            return Optional.empty();
        }
        String text = stored.trim();
        int colon = text.indexOf(':');
        try {
            if (colon > 0) {
                AlgorithmId algorithm = AlgorithmId.byId(text.substring(0, colon)).orElse(null);
                if (algorithm == null || algorithm.kind() != AlgorithmId.Kind.DIGEST) {
                    return Optional.empty();
                }
                byte[] bytes = HexFormat.of().parseHex(text.substring(colon + 1));
                return bytes.length == algorithm.maxOutputBytes()
                        ? Optional.of(new ContentDigest(algorithm, bytes, false)) : Optional.empty();
            }
            if (LEGACY_SHA256.matcher(text).matches()) {
                String hex = text.startsWith("0x") ? text.substring(2) : text;
                return Optional.of(new ContentDigest(AlgorithmId.SHA_256, HexFormat.of().parseHex(hex), true));
            }
        } catch (IllegalArgumentException malformedHex) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** Same algorithm and bytes; the format flag says how it was stored, not what it is. */
    @Override
    public boolean equals(Object other) {
        return other instanceof ContentDigest that
                && algorithm == that.algorithm && java.util.Arrays.equals(value, that.value);
    }

    @Override
    public int hashCode() {
        return 31 * algorithm.hashCode() + java.util.Arrays.hashCode(value);
    }

    @Override
    public String toString() {
        return format();
    }
}
