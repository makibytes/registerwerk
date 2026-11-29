package de.makibytes.registerwerk.stepup.internal;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Refuses to start while a TOTP secret is stored in plaintext, as versions before encryption at rest wrote it.
 * Verification never accepts such a value; refusing the start says why instead of locking the account out.
 */
@Component
class TotpSecretFormatCheck implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    TotpSecretFormatCheck(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        check();
    }

    void check() {
        Integer plaintext = jdbc.queryForObject(
                "SELECT count(*) FROM app_user WHERE totp_secret IS NOT NULL AND totp_secret NOT LIKE 'enc:%'",
                Integer.class);
        if (plaintext != null && plaintext > 0) {
            throw new IllegalStateException(plaintext + " TOTP secret(s) are stored in plaintext, a format this "
                    + "version does not read. Reset TOTP for those accounts (clear app_user.totp_secret and "
                    + "totp_enabled) and enrol them again (docs/platform/post-quantum.md).");
        }
    }
}
