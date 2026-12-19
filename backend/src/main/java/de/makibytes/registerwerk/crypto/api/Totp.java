package de.makibytes.registerwerk.crypto.api;

import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Optional;

/**
 * RFC 6238 time-based one-time codes on top of {@link MacService}: the HMAC is the purpose's MAC, so the hash behind a
 * code is chosen by policy and recorded per enrolment, not fixed in code. Only the three hashes of RFC 6238 exist as
 * {@code otpauth://} {@code algorithm=} values, so only those can be enrolled.
 */
public final class Totp {

    public static final int DIGITS = 6;

    private Totp() {
    }

    /** The {@code algorithm=} value of the key URI, or empty when authenticator apps have no name for the hash. */
    public static Optional<String> uriName(AlgorithmId algorithm) {
        return switch (algorithm) {
            case HMAC_SHA1 -> Optional.of("SHA1");
            case HMAC_SHA256 -> Optional.of("SHA256");
            case HMAC_SHA512 -> Optional.of("SHA512");
            default -> Optional.empty();
        };
    }

    /** The algorithm a stored enrolment names; a row from before the column existed is SHA-1. */
    public static AlgorithmId enrolled(String storedId) {
        if (storedId == null || storedId.isBlank()) {
            return AlgorithmId.HMAC_SHA1;
        }
        return AlgorithmId.byId(storedId.toLowerCase(Locale.ROOT)).filter(a -> uriName(a).isPresent())
                .orElseThrow(() -> new CryptoException("TOTP enrolment names an unsupported algorithm: " + storedId));
    }

    /** RFC 4226 section 5.3 dynamic truncation of HMAC(key, step); {@code step} is the RFC 6238 time step. */
    public static String code(MacService macs, AlgorithmId algorithm, byte[] key, long step) {
        byte[] hash = macs.mac(CryptoPurpose.TOTP, algorithm, key, ByteBuffer.allocate(8).putLong(step).array());
        int offset = hash[hash.length - 1] & 0x0F;
        int binary = ((hash[offset] & 0x7F) << 24)
                | ((hash[offset + 1] & 0xFF) << 16)
                | ((hash[offset + 2] & 0xFF) << 8)
                | (hash[offset + 3] & 0xFF);
        return String.format("%0" + DIGITS + "d", binary % (int) Math.pow(10, DIGITS));
    }
}
