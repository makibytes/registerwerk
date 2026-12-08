package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Evidence renewal tree: RFC 6962 hashing and unambiguous leaves")
class EvidenceRenewalTreeTest {

    private static final UnaryOperator<byte[]> SHA256 = data -> {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    };

    private static byte[] concat(byte prefix, byte[]... parts) {
        var out = new java.io.ByteArrayOutputStream();
        out.write(prefix);
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("tree heads match RFC 6962: empty, one leaf (the CT vector for an empty leaf), and an unbalanced tree")
    void rfc6962() {
        HexFormat hex = HexFormat.of();
        assertThat(hex.formatHex(EvidenceRenewalTree.root(SHA256, List.of())))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertThat(hex.formatHex(EvidenceRenewalTree.root(SHA256, List.of(new byte[0]))))
                .isEqualTo("6e340b9cffb37a989ca544e6bb780a2c78901d3fb33738768511a30617afa01d");

        byte[] a = {1}, b = {2}, c = {3};
        byte[] la = SHA256.apply(concat((byte) 0, a)), lb = SHA256.apply(concat((byte) 0, b)), lc = SHA256.apply(concat((byte) 0, c));
        byte[] ab = SHA256.apply(concat((byte) 1, la, lb));
        assertThat(EvidenceRenewalTree.root(SHA256, List.of(a, b))).isEqualTo(ab);
        // Three leaves split at two: H(1 ‖ H(1 ‖ a ‖ b) ‖ c), not H(1 ‖ a ‖ H(1 ‖ b ‖ c)).
        assertThat(EvidenceRenewalTree.root(SHA256, List.of(a, b, c))).isEqualTo(SHA256.apply(concat((byte) 1, ab, lc)));
        // Order matters.
        assertThat(EvidenceRenewalTree.root(SHA256, List.of(b, a))).isNotEqualTo(ab);
    }

    @Test
    @DisplayName("every field of an anchor is bound, and leaves of different types never encode alike")
    void leavesAreUnambiguous() {
        UUID id = UUID.randomUUID();
        LocalDate date = LocalDate.of(2026, 12, 8);
        byte[] hash = new byte[48];
        byte[] sig = {9, 9};
        byte[] base = EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "DAILY", date, 7, hash, sig));

        assertThat(EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "DAILY", date, 7, hash, sig)))
                .isEqualTo(base);
        assertThat(List.of(
                EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(UUID.randomUUID(), "DAILY", date, 7, hash, sig)),
                EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "ARCHIVED_UP_TO", date, 7, hash, sig)),
                EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "DAILY", date.plusDays(1), 7, hash, sig)),
                EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "DAILY", date, 8, hash, sig)),
                EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "DAILY", date, 7, new byte[47], sig)),
                EvidenceRenewalTree.anchorLeaf(new EvidenceRenewalTree.AnchorLeaf(id, "DAILY", date, 7, hash, null))))
                .allSatisfy(other -> assertThat(other).isNotEqualTo(base));

        // A tip and a renewal leaf over the same bytes differ by their type.
        assertThat(EvidenceRenewalTree.tipLeaf(7, hash)).isNotEqualTo(EvidenceRenewalTree.renewalLeaf(hash, sig, null));
        // Moving bytes between fields changes the encoding (length prefixes).
        assertThat(EvidenceRenewalTree.renewalLeaf(new byte[] {1, 2}, new byte[] {3}, null))
                .isNotEqualTo(EvidenceRenewalTree.renewalLeaf(new byte[] {1}, new byte[] {2, 3}, null));
    }

    @Test
    @DisplayName("the statement names its number, time (to the microsecond), hash, leaf count and root")
    void statement() {
        Instant at = Instant.parse("2026-12-08T00:25:00.123456Z");
        byte[] root = new byte[48];
        byte[] base = EvidenceRenewalTree.statement(1, at, AlgorithmId.SHA_384, 3, root);

        assertThat(new String(base, 4, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("RWER1");
        assertThat(List.of(
                EvidenceRenewalTree.statement(2, at, AlgorithmId.SHA_384, 3, root),
                EvidenceRenewalTree.statement(1, at.plusNanos(1000), AlgorithmId.SHA_384, 3, root),
                EvidenceRenewalTree.statement(1, at, AlgorithmId.SHA_512, 3, root),
                EvidenceRenewalTree.statement(1, at, AlgorithmId.SHA_384, 4, root),
                EvidenceRenewalTree.statement(1, at, AlgorithmId.SHA_384, 3, new byte[64])))
                .allSatisfy(other -> assertThat(other).isNotEqualTo(base));
    }
}
