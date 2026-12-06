package de.makibytes.registerwerk.webhook.internal;

import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import de.makibytes.registerwerk.crypto.api.ColumnSecretInventory;
import de.makibytes.registerwerk.crypto.api.JdbcSecretColumn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** Webhook signing secrets, current and previous (rotation window), for the KEK version inventory and re-wrap. */
@Component
public class WebhookSecretInventory extends ColumnSecretInventory {

    public WebhookSecretInventory(JdbcTemplate jdbc, EnvelopeCipherFactory envelopes, KeyWrapper kek) {
        super("WEBHOOK_SECRET", envelopes.forSecrets(kek), List.of(
                new JdbcSecretColumn(jdbc, "webhook_subscription", "id", "secret"),
                new JdbcSecretColumn(jdbc, "webhook_subscription", "id", "secret_previous_enc")), 200);
    }
}
