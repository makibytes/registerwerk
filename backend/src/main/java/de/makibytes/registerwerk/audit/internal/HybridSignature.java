package de.makibytes.registerwerk.audit.internal;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

/**
 * Encoding of a hybrid signature: the magic {@code RWH1}, the 64-byte Ed25519 signature and the
 * 3309-byte ML-DSA-65 signature. Both lengths are fixed by their standards.
 */
public final class HybridSignature {

    static final byte[] MAGIC = "RWH1".getBytes(StandardCharsets.US_ASCII);
    static final int ED25519_LENGTH = 64;
    static final int ML_DSA_65_LENGTH = 3309;
    static final int LENGTH = MAGIC.length + ED25519_LENGTH + ML_DSA_65_LENGTH;

    public record Parts(byte[] ed25519, byte[] mlDsa65) {}

    private HybridSignature() {
    }

    public static byte[] encode(byte[] ed25519, byte[] mlDsa65) {
        if (ed25519.length != ED25519_LENGTH || mlDsa65.length != ML_DSA_65_LENGTH) {
            throw new IllegalStateException("Unexpected signature lengths: Ed25519 " + ed25519.length
                    + ", ML-DSA-65 " + mlDsa65.length);
        }
        byte[] out = Arrays.copyOf(MAGIC, LENGTH);
        System.arraycopy(ed25519, 0, out, MAGIC.length, ED25519_LENGTH);
        System.arraycopy(mlDsa65, 0, out, MAGIC.length + ED25519_LENGTH, ML_DSA_65_LENGTH);
        return out;
    }

    /** Empty unless {@code signature} has the hybrid encoding. */
    public static Optional<Parts> parse(byte[] signature) {
        if (signature == null || signature.length != LENGTH
                || !Arrays.equals(signature, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) {
            return Optional.empty();
        }
        return Optional.of(new Parts(
                Arrays.copyOfRange(signature, MAGIC.length, MAGIC.length + ED25519_LENGTH),
                Arrays.copyOfRange(signature, MAGIC.length + ED25519_LENGTH, LENGTH)));
    }
}
