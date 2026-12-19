package de.makibytes.registerwerk.crypto.api;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The {@code RWS2} signature container: one or more signatures over the same data, each naming its algorithm and key.
 *
 * <pre>
 * "RWS2" ‖ u8 purposeLen ‖ purpose ‖ u8 n ‖ n × ( u16 algorithmCode ‖ u8 kidLen ‖ kid ‖ u32 length ‖ signature )
 * </pre>
 *
 * <p>All legs sign {@link #signedMessage}, which binds the purpose and the complete list of algorithms in front of the
 * data. A leg cut out of a composite therefore does not verify as a standalone signature (its message names the other
 * algorithms), and a signature made for one purpose does not verify for another. All legs must verify (AND).
 */
public record CompositeSignature(CryptoPurpose purpose, List<Leg> legs) {

    public static final byte[] MAGIC = "RWS2".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MESSAGE_PREFIX = "RWS2-signed-message".getBytes(StandardCharsets.US_ASCII);

    public record Leg(AlgorithmId algorithm, String kid, byte[] signature) {
        public Leg {
            signature = signature.clone();
        }

        @Override
        public byte[] signature() {
            return signature.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Leg that && algorithm == that.algorithm && kid.equals(that.kid)
                    && java.util.Arrays.equals(signature, that.signature);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(algorithm, kid) * 31 + java.util.Arrays.hashCode(signature);
        }
    }

    public CompositeSignature {
        legs = List.copyOf(legs);
        if (legs.isEmpty() || legs.size() > PurposePolicy.MAX_LEGS) {
            throw new IllegalArgumentException("A composite signature has 1 to " + PurposePolicy.MAX_LEGS + " legs");
        }
        Set<AlgorithmId> seen = new HashSet<>();
        for (Leg leg : legs) {
            if (!seen.add(leg.algorithm())) {
                throw new IllegalArgumentException("Algorithm " + leg.algorithm() + " appears twice");
            }
            if (leg.algorithm().kind() != AlgorithmId.Kind.SIGNATURE) {
                throw new IllegalArgumentException(leg.algorithm() + " is not a signature algorithm");
            }
            if (leg.kid().isEmpty() || leg.kid().getBytes(StandardCharsets.UTF_8).length > 255) {
                throw new IllegalArgumentException("A key id has 1 to 255 bytes");
            }
        }
    }

    public List<AlgorithmId> algorithms() {
        return legs.stream().map(Leg::algorithm).toList();
    }

    /** What every leg signs: purpose and algorithm list first, then the data. */
    public static byte[] signedMessage(CryptoPurpose purpose, List<AlgorithmId> algorithms, byte[] data) {
        byte[] purposeBytes = purpose.id().getBytes(StandardCharsets.US_ASCII);
        ByteBuffer out = ByteBuffer.allocate(MESSAGE_PREFIX.length + 1 + purposeBytes.length + 1
                + 2 * algorithms.size() + data.length);
        out.put(MESSAGE_PREFIX).put((byte) purposeBytes.length).put(purposeBytes).put((byte) algorithms.size());
        for (AlgorithmId algorithm : algorithms) {
            out.putShort((short) algorithm.code());
        }
        out.put(data);
        return out.array();
    }

    public byte[] signedMessage(byte[] data) {
        return signedMessage(purpose, algorithms(), data);
    }

    public byte[] encode() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(MAGIC);
        byte[] purposeBytes = purpose.id().getBytes(StandardCharsets.US_ASCII);
        out.write(purposeBytes.length);
        out.writeBytes(purposeBytes);
        out.write(legs.size());
        for (Leg leg : legs) {
            out.write(leg.algorithm().code() >>> 8);
            out.write(leg.algorithm().code());
            byte[] kid = leg.kid().getBytes(StandardCharsets.UTF_8);
            out.write(kid.length);
            out.writeBytes(kid);
            byte[] signature = leg.signature();
            out.write(signature.length >>> 24);
            out.write(signature.length >>> 16);
            out.write(signature.length >>> 8);
            out.write(signature.length);
            out.writeBytes(signature);
        }
        return out.toByteArray();
    }

    /** True when {@code bytes} starts with the container's magic. */
    public static boolean looksLike(byte[] bytes) {
        if (bytes == null || bytes.length < MAGIC.length) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (bytes[i] != MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /** Strict parse: unknown algorithm codes, trailing bytes and truncated fields are errors. */
    public static CompositeSignature decode(byte[] bytes) {
        if (!looksLike(bytes)) {
            throw new MalformedSignatureException("not an RWS2 container");
        }
        ByteBuffer in = ByteBuffer.wrap(bytes);
        in.position(MAGIC.length);
        try {
            int purposeLength = u8(in);
            String purposeText = new String(take(in, purposeLength), StandardCharsets.US_ASCII);
            CryptoPurpose purpose = CryptoPurpose.byId(purposeText)
                    .filter(p -> p.id().equals(purposeText))
                    .orElseThrow(() -> new MalformedSignatureException("unknown purpose '" + purposeText + "'"));
            int count = u8(in);
            if (count < 1 || count > PurposePolicy.MAX_LEGS) {
                throw new MalformedSignatureException("leg count " + count + " out of range");
            }
            List<Leg> legs = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int code = in.getShort() & 0xFFFF;
                AlgorithmId algorithm = AlgorithmId.byCode(code).orElseThrow(() ->
                        new MalformedSignatureException("unknown algorithm code 0x" + Integer.toHexString(code)));
                String kid = new String(take(in, u8(in)), StandardCharsets.UTF_8);
                long length = in.getInt() & 0xFFFFFFFFL;
                if (length > in.remaining()) {
                    throw new MalformedSignatureException("signature length " + length + " exceeds the data");
                }
                legs.add(new Leg(algorithm, kid, take(in, (int) length)));
            }
            if (in.hasRemaining()) {
                throw new MalformedSignatureException(in.remaining() + " trailing bytes");
            }
            return new CompositeSignature(purpose, legs);
        } catch (java.nio.BufferUnderflowException truncated) {
            throw new MalformedSignatureException("truncated container");
        } catch (IllegalArgumentException invalid) {
            throw new MalformedSignatureException(invalid.getMessage());
        }
    }

    private static int u8(ByteBuffer in) {
        return in.get() & 0xFF;
    }

    private static byte[] take(ByteBuffer in, int length) {
        if (length > in.remaining()) {
            throw new java.nio.BufferUnderflowException();
        }
        byte[] out = new byte[length];
        in.get(out);
        return out;
    }

    /** The container could not be parsed. Distinct from a well-formed signature that does not verify. */
    public static class MalformedSignatureException extends CryptoException {
        public MalformedSignatureException(String message) {
            super("Malformed RWS2 signature: " + message);
        }
    }
}
