package de.makibytes.registerwerk.travelrule.internal;

import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import de.makibytes.registerwerk.crypto.api.ColumnSecretInventory;
import de.makibytes.registerwerk.crypto.api.JdbcSecretColumn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** Travel Rule peer HMAC keys ({@code travel_rule_peer.hmac_key_ciphertext}) for the KEK version inventory and re-wrap. */
@Component
public class TravelRulePeerKeyInventory extends ColumnSecretInventory {

    public TravelRulePeerKeyInventory(JdbcTemplate jdbc, EnvelopeCipherFactory envelopes, KeyWrapper kek) {
        super("TRAVEL_RULE_PEER_KEY", envelopes.forSecrets(kek), List.of(
                new JdbcSecretColumn(jdbc, "travel_rule_peer", "vasp_id", "hmac_key_ciphertext", "key_kid", kek::keyId),
                new JdbcSecretColumn(jdbc, "travel_rule_peer", "vasp_id", "hmac_key_previous_ciphertext")), 200);
    }
}
