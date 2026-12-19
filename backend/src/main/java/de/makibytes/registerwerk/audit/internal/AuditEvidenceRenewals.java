package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DigestService;
import de.makibytes.registerwerk.crypto.api.TimestampService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads the evidence renewals ({@code audit_evidence_renewal}) and works out what they still carry.
 *
 * <p>Every renewal's tree is recomputed from the anchors, the chain row at its tip and the renewal before it, so a
 * rewritten anchor or renewal is a break. Then, from the newest renewal back, the first one whose own signature still
 * counts (and whose tree hash is not declared broken) <em>carries</em> itself, every renewal before it (each is a leaf
 * of the next) and the chain up to its tip: a row or anchor signature there that verifies but no longer counts (an
 * algorithm declared broken, a key marked compromised later) is still evidence. Renewals newer than the carrying one
 * must not be invalid, but carry nothing.
 */
@Component
class AuditEvidenceRenewals {

    private final JdbcTemplate jdbc;
    private final DigestService digests;
    private final AuditSignatures signatures;
    private final TimestampService timestamps;
    private final CryptoPolicy policy;

    AuditEvidenceRenewals(JdbcTemplate jdbc, DigestService digests, AuditSignatures signatures, TimestampService timestamps,
                          CryptoPolicy policy) {
        this.jdbc = jdbc;
        this.digests = digests;
        this.signatures = signatures;
        this.timestamps = timestamps;
        this.policy = policy;
    }

    record Stored(long renewalNo, Instant renewedAt, String reason, String digestAlg, List<UUID> anchorIds,
                  Long tipSequenceNo, byte[] tipEntryHash, byte[] merkleRoot, byte[] sig, byte[] timestampToken) {

        int leafCount() {
            return (renewalNo > 1 ? 1 : 0) + anchorIds.size() + (tipSequenceNo != null ? 1 : 0);
        }

        byte[] statement(AlgorithmId digest) {
            return EvidenceRenewalTree.statement(renewalNo, renewedAt, digest, leafCount(), merkleRoot);
        }

        /** This renewal as the first leaf of the next one. */
        byte[] asLeaf(AlgorithmId digest) {
            return EvidenceRenewalTree.renewalLeaf(statement(digest), sig, timestampToken);
        }
    }

    /**
     * @param signature  what the renewal's own signature is worth now
     * @param timestamp  the check of its timestamp token, or null without one
     * @param carrying   the newest renewal that still counts by itself
     * @param carried    covered by the carrying renewal (or the carrying one itself)
     */
    record Status(Stored renewal, AuditSignatures.Check signature, TimestampService.Check timestamp, boolean carrying,
                  boolean carried) {
    }

    /**
     * @param problem      a break (a rewritten anchor, chain row or renewal, an invalid signature or timestamp), or null
     * @param problemSeq   the chain position of the break, when it has one
     * @param carriedUpTo  the chain is carried up to this sequence number; -1 when nothing is carried
     */
    record Coverage(String problem, Long problemSeq, long carriedUpTo, List<Status> renewals) {

        static final Coverage NONE = new Coverage(null, null, -1, List.of());

        Optional<Status> carrying() {
            return renewals.stream().filter(Status::carrying).findFirst();
        }
    }

    Optional<Stored> latest() {
        List<Stored> rows = jdbc.query(SELECT + " ORDER BY renewal_no DESC LIMIT 1", AuditEvidenceRenewals::stored);
        return rows.stream().findFirst();
    }

    List<Stored> all() {
        return jdbc.query(SELECT + " ORDER BY renewal_no", AuditEvidenceRenewals::stored);
    }

    /** Every anchor, in the order a new renewal lists them. */
    List<EvidenceRenewalTree.AnchorLeaf> anchors() {
        return jdbc.query("SELECT id, kind, anchor_date, sequence_no, entry_hash, sig FROM audit_chain_anchor "
                + "ORDER BY created_at, id", (rs, i) -> anchor(rs));
    }

    Coverage coverage() {
        List<Stored> renewals = all();
        if (renewals.isEmpty()) {
            return Coverage.NONE;
        }
        Map<UUID, EvidenceRenewalTree.AnchorLeaf> anchors = new HashMap<>();
        for (EvidenceRenewalTree.AnchorLeaf anchor : anchors()) {
            anchors.put(anchor.id(), anchor);
        }
        Stored previous = null;
        for (int i = 0; i < renewals.size(); i++) {
            Stored renewal = renewals.get(i);
            if (renewal.renewalNo() != i + 1) {
                return broken("renewal " + (i + 1) + " is missing (renewal numbers are not consecutive)", null);
            }
            Optional<AlgorithmId> digest = AlgorithmId.byId(renewal.digestAlg());
            if (digest.isEmpty() || digest.get().kind() != AlgorithmId.Kind.DIGEST) {
                return broken("renewal " + renewal.renewalNo() + " names an unknown hash " + renewal.digestAlg(), null);
            }
            List<byte[]> leaves = new ArrayList<>();
            if (previous != null) {
                leaves.add(previous.asLeaf(AlgorithmId.byId(previous.digestAlg()).orElseThrow()));
            }
            for (UUID id : renewal.anchorIds()) {
                EvidenceRenewalTree.AnchorLeaf anchor = anchors.get(id);
                if (anchor == null) {
                    return broken("renewal " + renewal.renewalNo() + " covers anchor " + id + ", which is missing", null);
                }
                leaves.add(EvidenceRenewalTree.anchorLeaf(anchor));
            }
            if (renewal.tipSequenceNo() != null) {
                List<byte[]> row = jdbc.queryForList("SELECT entry_hash FROM audit_event WHERE sequence_no = ?",
                        byte[].class, renewal.tipSequenceNo());
                if (row.isEmpty() || !Arrays.equals(row.get(0), renewal.tipEntryHash())) {
                    return broken("renewal " + renewal.renewalNo() + " covers sequence_no " + renewal.tipSequenceNo()
                            + (row.isEmpty() ? ", which is missing" : ", whose hash differs (history rewritten)"),
                            renewal.tipSequenceNo());
                }
                leaves.add(EvidenceRenewalTree.tipLeaf(renewal.tipSequenceNo(), renewal.tipEntryHash()));
            }
            AlgorithmId hash = digest.get();
            byte[] root = EvidenceRenewalTree.root(data -> digests.hashWith(hash, data), leaves);
            if (!Arrays.equals(root, renewal.merkleRoot())) {
                return broken("renewal " + renewal.renewalNo()
                        + ": the hash tree does not match (an anchor or an earlier renewal was rewritten)", renewal.tipSequenceNo());
            }
            previous = renewal;
        }

        Status[] statuses = new Status[renewals.size()];
        boolean carried = false;
        long carriedUpTo = -1;
        for (int i = renewals.size() - 1; i >= 0; i--) {
            Stored renewal = renewals.get(i);
            AlgorithmId hash = AlgorithmId.byId(renewal.digestAlg()).orElseThrow();
            byte[] statement = renewal.statement(hash);
            AuditSignatures.Check signature = signatures.check(CryptoPurpose.AUDIT_ANCHOR, false, statement, renewal.sig());
            TimestampService.Check timestamp = renewal.timestampToken() == null ? null
                    : timestamps.check(EvidenceRenewalTree.timestamped(statement, renewal.sig()), renewal.timestampToken());
            boolean carrying = false;
            if (!carried) {
                // Not bound by a later renewal: its own signature and timestamp have to hold.
                if (signature.standing() == AuditSignatures.Standing.INVALID) {
                    return broken("renewal " + renewal.renewalNo() + ": " + signature.problem(), renewal.tipSequenceNo());
                }
                if (timestamp != null && !timestamp.valid()) {
                    return broken("renewal " + renewal.renewalNo() + ": timestamp " + timestamp.problem(), renewal.tipSequenceNo());
                }
                if (signature.evidence() && policy.state(hash) != AlgorithmState.BROKEN) {
                    carried = true;
                    carrying = true;
                    carriedUpTo = renewal.tipSequenceNo() != null ? renewal.tipSequenceNo() : -1;
                }
            }
            statuses[i] = new Status(renewal, signature, timestamp, carrying, carried);
        }
        return new Coverage(null, null, carriedUpTo, List.of(statuses));
    }

    private static Coverage broken(String problem, Long seq) {
        return new Coverage(problem, seq, -1, List.of());
    }

    private static final String SELECT = "SELECT renewal_no, renewed_at, reason, digest_alg, anchor_ids, tip_sequence_no, "
            + "tip_entry_hash, merkle_root, sig, timestamp_token FROM audit_evidence_renewal";

    private static Stored stored(ResultSet rs, int row) throws SQLException {
        Array array = rs.getArray("anchor_ids");
        List<UUID> ids = new ArrayList<>();
        for (Object id : (Object[]) array.getArray()) {
            ids.add(id instanceof UUID uuid ? uuid : UUID.fromString(id.toString()));
        }
        long tip = rs.getLong("tip_sequence_no");
        Long tipSequenceNo = rs.wasNull() ? null : tip;
        return new Stored(rs.getLong("renewal_no"), rs.getTimestamp("renewed_at").toInstant(), rs.getString("reason"),
                rs.getString("digest_alg"), List.copyOf(ids), tipSequenceNo, rs.getBytes("tip_entry_hash"),
                rs.getBytes("merkle_root"), rs.getBytes("sig"), rs.getBytes("timestamp_token"));
    }

    private static EvidenceRenewalTree.AnchorLeaf anchor(ResultSet rs) throws SQLException {
        return new EvidenceRenewalTree.AnchorLeaf(rs.getObject("id", UUID.class), rs.getString("kind"),
                rs.getObject("anchor_date", LocalDate.class), rs.getLong("sequence_no"), rs.getBytes("entry_hash"),
                rs.getBytes("sig"));
    }
}
