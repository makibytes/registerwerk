package de.makibytes.registerwerk.travelrule.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipher;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.Hashes;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import de.makibytes.registerwerk.crypto.api.MacService;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.travelrule.events.TravelRuleControlEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per-peer credentials of the inbound Travel Rule inbox (6-29). Each registered peer VASP owns a random
 * HMAC key (envelope-encrypted at rest, AAD bound to the peer id). A request is authentic only if its
 * {@code X-Registerwerk-Peer-Signature} carries a valid HMAC over {@code timestamp|vaspId|sha256(body)}, the
 * timestamp is inside the freshness window, and the signature has not been seen before (replay cache).
 * The authenticated peer id - never a free header - is what the inbox dedups and attributes on.
 *
 * <p><b>Signature header.</b> {@code v1=<hex>} is HMAC-SHA-256 (a bare hex value is read as {@code v1}); any other
 * MAC the crypto policy accepts for {@code travel-rule-mac} is written as its algorithm id, for example
 * {@code hmac-sha384=<hex>}. Several entries may be given, separated by commas, and one valid entry suffices, so a
 * peer can send both schemes while it switches. An entry with a scheme this deployment does not know is ignored; a
 * header without a usable entry is refused. An algorithm declared {@code BROKEN} never verifies.
 *
 * <p><b>Key rotation.</b> Registering a peer again replaces its key. For
 * {@code registerwerk.travel-rule.key-rotation-overlap-seconds} (default 24 h) the previous key still verifies, so
 * the peer can switch without a gap; {@code immediate} (suspected compromise) and disabling the peer end the overlap.
 */
@Service
public class TravelRulePeerService {

    private final JdbcTemplate jdbc;
    private final EnvelopeCipher cipher;
    private final KeyWrapper kek;
    private final MacService macs;
    private final ApplicationEventPublisher events;
    private final TravelRuleProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    TravelRulePeerService(JdbcTemplate jdbc, EnvelopeCipherFactory envelopes, KeyWrapper kek, MacService macs,
                          ApplicationEventPublisher events, TravelRuleProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.macs = macs;
        this.cipher = envelopes.forSecrets(kek);
        this.kek = kek;
        this.events = events;
        this.properties = properties;
        this.clock = clock;
    }

    public record PeerView(String vaspId, String legalName, String lei, String status, Instant createdAt) {}

    /**
     * The key is returned exactly once; it is never readable again. {@code previousKeyValidUntil} is set when the
     * peer's earlier key still verifies for a while (a rotation with overlap), otherwise null.
     */
    public record CreatedPeer(PeerView peer, String hmacKey, Instant previousKeyValidUntil) {}

    @Transactional
    public CreatedPeer register(String vaspId, String legalName, String lei, UUID actorId, String actorRole,
                                UUID approverId) {
        return register(vaspId, legalName, lei, false, actorId, actorRole, approverId);
    }

    /**
     * @param immediate no overlap: the peer's earlier key stops verifying now (use when it may have leaked)
     */
    @Transactional
    public CreatedPeer register(String vaspId, String legalName, String lei, boolean immediate, UUID actorId,
                                String actorRole, UUID approverId) {
        if (approverId == null) {
            throw new AccessDeniedException("Registering a Travel Rule peer requires a second approver");
        }
        String id = vaspId.trim();
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        // Re-registering rotates the key but NEVER reactivates a DISABLED peer: that is the explicit enable() action
        // (own dual-control + audit). "inserted" is xmax = 0 on the returned row, so "rotated" is truthful.
        // The earlier key of an ACTIVE peer keeps verifying for the overlap; a DISABLED peer's does not (it is dropped).
        int overlap = immediate ? 0 : Math.max(0, properties.getKeyRotationOverlapSeconds());
        Boolean inserted = jdbc.queryForObject("""
            INSERT INTO travel_rule_peer (vasp_id, legal_name, lei, hmac_key_ciphertext, key_kid, status,
                                          created_by, second_approver_id)
            VALUES (?,?,?,?,?,'ACTIVE',?,?)
            ON CONFLICT (vasp_id) DO UPDATE SET
                hmac_key_previous_ciphertext = CASE WHEN ? > 0 AND travel_rule_peer.status = 'ACTIVE'
                    THEN travel_rule_peer.hmac_key_ciphertext END,
                previous_key_valid_until = CASE WHEN ? > 0 AND travel_rule_peer.status = 'ACTIVE'
                    AND travel_rule_peer.hmac_key_ciphertext IS NOT NULL
                    THEN now() + make_interval(secs => ?) END,
                hmac_key_ciphertext = EXCLUDED.hmac_key_ciphertext,
                key_kid = EXCLUDED.key_kid, legal_name = EXCLUDED.legal_name, lei = EXCLUDED.lei,
                created_by = EXCLUDED.created_by, second_approver_id = EXCLUDED.second_approver_id, updated_at = now()
            RETURNING (xmax = 0)
            """, Boolean.class, id, legalName, lei, cipher.encrypt(key, aad(id)), kek.keyId(), actorId, approverId,
                overlap, overlap, overlap);
        boolean rotated = !Boolean.TRUE.equals(inserted);
        Timestamp until = jdbc.queryForObject(
                "SELECT previous_key_valid_until FROM travel_rule_peer WHERE vasp_id = ?", Timestamp.class, id);
        Instant previousUntil = until == null ? null : until.toInstant();
        PeerView peer = view(id);
        events.publishEvent(new TravelRuleControlEvent(TravelRuleControlEvent.PEER_CREATED, "TravelRulePeer",
                UUID.nameUUIDFromBytes(id.toLowerCase().getBytes(StandardCharsets.UTF_8)), actorId, actorRole,
                approverId, Map.of("vaspId", id, "rotated", rotated, "status", peer.status(),
                        "previousKeyValidUntil", previousUntil == null ? "" : previousUntil.toString())));
        return new CreatedPeer(peer, key, previousUntil);
    }

    @Transactional
    public void disable(String vaspId, UUID actorId, String actorRole, UUID approverId) {
        if (approverId == null) {
            throw new AccessDeniedException("Disabling a Travel Rule peer requires a second approver");
        }
        int n = jdbc.update("UPDATE travel_rule_peer SET status='DISABLED', hmac_key_previous_ciphertext=NULL, "
                + "previous_key_valid_until=NULL, updated_at=now() WHERE vasp_id=?", vaspId);
        if (n == 0) {
            throw new EntityNotFoundException("TravelRulePeer", UUID.nameUUIDFromBytes(vaspId.toLowerCase().getBytes(StandardCharsets.UTF_8)));
        }
        events.publishEvent(new TravelRuleControlEvent(TravelRuleControlEvent.PEER_DISABLED, "TravelRulePeer",
                UUID.nameUUIDFromBytes(vaspId.toLowerCase().getBytes(StandardCharsets.UTF_8)), actorId, actorRole,
                approverId, Map.of("vaspId", vaspId)));
    }

    /** The only way back from DISABLED (a plain re-registration rotates the key but keeps the status). */
    @Transactional
    public void enable(String vaspId, UUID actorId, String actorRole, UUID approverId) {
        if (approverId == null) {
            throw new AccessDeniedException("Enabling a Travel Rule peer requires a second approver");
        }
        int n = jdbc.update("UPDATE travel_rule_peer SET status='ACTIVE', updated_at=now() WHERE vasp_id=?", vaspId);
        if (n == 0) {
            throw new EntityNotFoundException("TravelRulePeer", UUID.nameUUIDFromBytes(vaspId.toLowerCase().getBytes(StandardCharsets.UTF_8)));
        }
        events.publishEvent(new TravelRuleControlEvent(TravelRuleControlEvent.PEER_ENABLED, "TravelRulePeer",
                UUID.nameUUIDFromBytes(vaspId.toLowerCase().getBytes(StandardCharsets.UTF_8)), actorId, actorRole,
                approverId, Map.of("vaspId", vaspId)));
    }

    @Transactional(readOnly = true)
    public List<PeerView> list() {
        return jdbc.query("SELECT vasp_id, legal_name, lei, status, created_at FROM travel_rule_peer ORDER BY vasp_id",
                (rs, i) -> new PeerView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant()));
    }

    private PeerView view(String vaspId) {
        return jdbc.query("SELECT vasp_id, legal_name, lei, status, created_at FROM travel_rule_peer WHERE vasp_id=?",
                (rs, i) -> new PeerView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant()), vaspId).get(0);
    }

    /**
     * Authenticates an inbox request. Returns the peer id as stored in the register (the only identity the
     * caller may act as) or throws {@link AccessDeniedException}; the reason is deliberately generic.
     */
    @Transactional
    public String authenticate(String claimedVaspId, String timestamp, String signature, byte[] body) {
        if (claimedVaspId == null || claimedVaspId.isBlank() || timestamp == null || signature == null) {
            throw denied();
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw denied();
        }
        long now = Instant.now(clock).getEpochSecond();
        if (Math.abs(now - ts) > properties.getInboundWindowSeconds()) {
            throw denied();
        }
        List<Presented> presented = parseSignatures(signature);
        if (presented.isEmpty()) {
            throw denied();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT vasp_id, hmac_key_ciphertext, hmac_key_previous_ciphertext, previous_key_valid_until
              FROM travel_rule_peer
             WHERE LOWER(vasp_id) = LOWER(?) AND status = 'ACTIVE' AND hmac_key_ciphertext IS NOT NULL
            """, claimedVaspId.trim());
        if (rows.isEmpty()) {
            throw denied();
        }
        Map<String, Object> row = rows.get(0);
        String peerId = (String) row.get("vasp_id");
        byte[] message = signingMessage(timestamp.trim(), peerId, body);
        List<String> ciphertexts = new ArrayList<>();
        ciphertexts.add((String) row.get("hmac_key_ciphertext"));
        String previous = (String) row.get("hmac_key_previous_ciphertext");
        if (previous != null && previousStillValid(row.get("previous_key_valid_until"))) {
            ciphertexts.add(previous);
        }
        byte[] verified = null;
        for (String ciphertext : ciphertexts) {
            byte[] key = cipher.decrypt(ciphertext, aad(peerId)).getBytes(StandardCharsets.UTF_8);
            for (Presented p : presented) {
                if (macs.verify(CryptoPurpose.TRAVEL_RULE_MAC, p.algorithm(), key, message, p.tag())) {
                    verified = p.tag();
                    break;
                }
            }
            if (verified != null) {
                break;
            }
        }
        if (verified == null) {
            throw denied();
        }
        int fresh = jdbc.update("INSERT INTO travel_rule_replay (vasp_id, signature_hash) VALUES (?,?) ON CONFLICT DO NOTHING",
                peerId, Hashes.sha256Hex(HexFormat.of().formatHex(verified)));
        if (fresh == 0) {
            throw denied();
        }
        return peerId;
    }

    private boolean previousStillValid(Object validUntil) {
        Instant until = switch (validUntil) {
            case Timestamp t -> t.toInstant();
            case java.time.OffsetDateTime o -> o.toInstant();
            case Instant i -> i;
            case null, default -> null;
        };
        return until != null && until.isAfter(Instant.now(clock));
    }

    private record Presented(AlgorithmId algorithm, byte[] tag) { }

    private static final int MAX_SIGNATURE_ENTRIES = 4;

    /** The entries of the signature header that name a MAC scheme and carry well-formed hex. */
    static List<Presented> parseSignatures(String header) {
        List<Presented> out = new ArrayList<>();
        for (String entry : header.split(",")) {
            if (out.size() >= MAX_SIGNATURE_ENTRIES) {
                break;
            }
            String text = entry.trim();
            int eq = text.indexOf('=');
            String scheme = eq < 0 ? "v1" : text.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT);
            String hex = (eq < 0 ? text : text.substring(eq + 1)).trim();
            AlgorithmId algorithm = "v1".equals(scheme) ? AlgorithmId.HMAC_SHA256
                    : AlgorithmId.byId(scheme).filter(a -> a.kind() == AlgorithmId.Kind.MAC).orElse(null);
            if (algorithm == null || hex.isEmpty() || hex.length() % 2 != 0) {
                continue;
            }
            try {
                out.add(new Presented(algorithm, HexFormat.of().parseHex(hex)));
            } catch (IllegalArgumentException malformed) {
                // not hex: ignored like an unknown scheme
            }
        }
        return out;
    }

    /** What every scheme signs: {@code timestamp|vaspId|sha256hex(body)}. */
    private static byte[] signingMessage(String timestamp, String vaspId, byte[] body) {
        return (timestamp + "|" + vaspId + "|" + Hashes.sha256Hex(body)).getBytes(StandardCharsets.UTF_8);
    }

    /** What a peer computes for scheme {@code v1}: hex(HMAC-SHA256(key, timestamp|vaspId|sha256hex(body))). */
    public static String sign(String key, String timestamp, String vaspId, byte[] body) {
        return HexFormat.of().formatHex(MacService.defaults().mac(CryptoPurpose.TRAVEL_RULE_MAC,
                key.getBytes(StandardCharsets.UTF_8), signingMessage(timestamp, vaspId, body)));
    }

    @Transactional
    public int purgeReplayCache() {
        return jdbc.update("DELETE FROM travel_rule_replay WHERE seen_at < now() - make_interval(secs => ?)",
                properties.getInboundWindowSeconds() * 3);
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Invalid Travel Rule peer credential");
    }

    private static String aad(String vaspId) {
        return "travel-rule-peer:" + vaspId;
    }
}
