package de.makibytes.registerwerk.customer.internal;

import de.makibytes.registerwerk.shared.RegisterClock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Numbers legal entities and assets from one database sequence, so numbers stay unique across restarts and across
 * instances. The year is the register's; the counter does not start again with it.
 */
@Component
public class EntityNumberGenerator {

    private final JdbcTemplate jdbc;
    private final RegisterClock clock;

    public EntityNumberGenerator(JdbcTemplate jdbc, RegisterClock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Generates a unique entity number in the format {@code ENT-YYYY-NNNNNN}.
     *
     * @return e.g. "ENT-2026-000001"
     */
    public String generateEntityNumber() {
        Long next = jdbc.queryForObject("SELECT nextval('registry_number_seq')", Long.class);
        return String.format("ENT-%d-%06d", clock.today().getYear(), next);
    }
}
