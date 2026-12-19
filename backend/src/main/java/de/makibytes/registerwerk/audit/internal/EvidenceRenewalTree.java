package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * The hash tree and the signed statement of an evidence renewal.
 *
 * <p>The tree follows RFC 6962 (Certificate Transparency): a leaf hashes as {@code H(0x00 ‖ leaf)}, a node as
 * {@code H(0x01 ‖ left ‖ right)}, split at the largest power of two below the leaf count. {@code H} is the algorithm
 * the renewal names. Every field of a leaf is length-prefixed and every leaf starts with its type, so no two leaves of
 * different content encode alike. The leaves are, in order: the previous renewal (its statement, signature and
 * timestamp), every anchor, and the chain tip.
 */
final class EvidenceRenewalTree {

    /** Starts every renewal statement; keeps a renewal signature apart from an anchor signature of the same key. */
    static final String STATEMENT_MAGIC = "RWER1";

    private static final byte LEAF = 0x00;
    private static final byte NODE = 0x01;

    private EvidenceRenewalTree() {
    }

    record AnchorLeaf(UUID id, String kind, LocalDate anchorDate, long sequenceNo, byte[] entryHash, byte[] sig) {
    }

    static byte[] anchorLeaf(AnchorLeaf anchor) {
        return fields(text("anchor"), text(anchor.id().toString()), text(anchor.kind()),
                text(anchor.anchorDate().toString()), number(anchor.sequenceNo()), anchor.entryHash(),
                anchor.sig() != null ? anchor.sig() : new byte[0]);
    }

    static byte[] tipLeaf(long sequenceNo, byte[] entryHash) {
        return fields(text("tip"), number(sequenceNo), entryHash);
    }

    /** The previous renewal as a leaf: its statement (with its root), its signature and its timestamp, if any. */
    static byte[] renewalLeaf(byte[] statement, byte[] sig, byte[] timestampToken) {
        return fields(text("renewal"), statement, sig, timestampToken != null ? timestampToken : new byte[0]);
    }

    /** What a renewal signs: its number, time, hash algorithm, leaf count and tree root. */
    static byte[] statement(long renewalNo, Instant renewedAt, AlgorithmId digest, int leafCount, byte[] root) {
        long micros = ChronoUnit.MICROS.between(Instant.EPOCH, renewedAt);
        return fields(text(STATEMENT_MAGIC), number(renewalNo), number(micros), text(digest.id()), number(leafCount), root);
    }

    /** What the timestamp authority stamps: the statement and the signature over it. */
    static byte[] timestamped(byte[] statement, byte[] sig) {
        return fields(statement, sig);
    }

    /** The RFC 6962 tree head over {@code leaves}; {@code H()} of nothing for no leaves. */
    static byte[] root(UnaryOperator<byte[]> hash, List<byte[]> leaves) {
        if (leaves.isEmpty()) {
            return hash.apply(new byte[0]);
        }
        return subtree(hash, leaves, 0, leaves.size());
    }

    private static byte[] subtree(UnaryOperator<byte[]> hash, List<byte[]> leaves, int from, int to) {
        int n = to - from;
        if (n == 1) {
            return hash.apply(concat(new byte[] {LEAF}, leaves.get(from)));
        }
        int k = Integer.highestOneBit(n - 1);
        return hash.apply(concat(new byte[] {NODE}, subtree(hash, leaves, from, from + k), subtree(hash, leaves, from + k, to)));
    }

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] number(long value) {
        return ByteBuffer.allocate(8).putLong(value).array();
    }

    private static byte[] fields(byte[]... fields) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] field : fields) {
            out.writeBytes(ByteBuffer.allocate(4).putInt(field.length).array());
            out.writeBytes(field);
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
