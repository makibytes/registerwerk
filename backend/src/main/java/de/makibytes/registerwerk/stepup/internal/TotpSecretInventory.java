package de.makibytes.registerwerk.stepup.internal;

import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import de.makibytes.registerwerk.crypto.api.ColumnSecretInventory;
import de.makibytes.registerwerk.crypto.api.JdbcSecretColumn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** Operator TOTP secrets ({@code app_user.totp_secret}) for the KEK version inventory and re-wrap. */
@Component
public class TotpSecretInventory extends ColumnSecretInventory {

    public TotpSecretInventory(JdbcTemplate jdbc, EnvelopeCipherFactory envelopes, KeyWrapper kek) {
        super("TOTP_SECRET", envelopes.forSecrets(kek),
                List.of(new JdbcSecretColumn(jdbc, "app_user", "id", "totp_secret", "totp_secret_kid", kek::keyId)), 200);
    }
}
