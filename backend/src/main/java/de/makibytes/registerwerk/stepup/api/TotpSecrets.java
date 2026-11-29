package de.makibytes.registerwerk.stepup.api;

import java.util.UUID;

/** Encrypts a TOTP secret for an account row, as enrolment stores it (used by the demo data seeder). */
public interface TotpSecrets {

    /** The ciphertext to store; bound to {@code userId}. */
    String encrypt(UUID userId, String base32Secret);

    /** The key-id to record beside it ({@code totp_secret_kid}). */
    String kid();
}
