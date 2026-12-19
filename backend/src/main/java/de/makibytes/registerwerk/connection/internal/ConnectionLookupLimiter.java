package de.makibytes.registerwerk.connection.internal;

import de.makibytes.registerwerk.shared.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Looking an investor up is the only place where an identifier can be guessed, so it is counted per requesting
 * entity, in the database so that every replica sees the same count. It also remembers what was found: only an
 * investor found this way can be asked, which keeps the request endpoint from being used to get round the limit.
 */
@Component
class ConnectionLookupLimiter {

    private final JdbcTemplate jdbc;
    private final int limit;
    private final long windowSeconds;
    private final long validSeconds;

    ConnectionLookupLimiter(JdbcTemplate jdbc,
                            @Value("${registerwerk.connection.lookup-limit:20}") int limit,
                            @Value("${registerwerk.connection.lookup-window-minutes:60}") long windowMinutes,
                            @Value("${registerwerk.connection.lookup-valid-minutes:15}") long validMinutes) {
        this.jdbc = jdbc;
        this.limit = limit;
        this.windowSeconds = windowMinutes * 60;
        this.validSeconds = validMinutes * 60;
    }

    /**
     * Counts one lookup, found or not. The caller must not hold a transaction: a lookup that finds nothing ends in
     * an exception, which must not take the count back with it.
     */
    void count(UUID requesterEntityId) {
        record Window(int count, double leftSeconds) {}
        Window window = jdbc.queryForObject("""
                INSERT INTO connection_lookup_window AS w (requester_entity_id, window_start, lookup_count)
                VALUES (?, now(), 1)
                ON CONFLICT (requester_entity_id) DO UPDATE SET
                    lookup_count = CASE WHEN w.window_start > now() - make_interval(secs => ?)
                                        THEN w.lookup_count + 1 ELSE 1 END,
                    window_start = CASE WHEN w.window_start > now() - make_interval(secs => ?)
                                        THEN w.window_start ELSE now() END
                RETURNING lookup_count, ? - EXTRACT(EPOCH FROM (now() - window_start)) AS left_seconds
                """, (rs, row) -> new Window(rs.getInt(1), rs.getDouble(2)),
                requesterEntityId, (double) windowSeconds, (double) windowSeconds, (double) windowSeconds);
        if (window.count() > limit) {
            throw new TooManyRequestsException("Too many lookups. Try again later.",
                    (long) Math.ceil(window.leftSeconds()));
        }
    }

    void remember(UUID requesterEntityId, UUID targetEntityId) {
        jdbc.update("""
                INSERT INTO connection_lookup_hit (requester_entity_id, target_entity_id, looked_up_at)
                VALUES (?, ?, now())
                ON CONFLICT (requester_entity_id, target_entity_id) DO UPDATE SET looked_up_at = now()
                """, requesterEntityId, targetEntityId);
    }

    boolean wasFound(UUID requesterEntityId, UUID targetEntityId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM connection_lookup_hit
                               WHERE requester_entity_id = ? AND target_entity_id = ?
                                 AND looked_up_at > now() - make_interval(secs => ?))
                """, Boolean.class, requesterEntityId, targetEntityId, (double) validSeconds));
    }
}
