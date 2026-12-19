package de.makibytes.registerwerk.crypto.api;

import java.time.Instant;

/**
 * RFC 3161 timestamps from the register's timestamp authority ({@code registerwerk.docsig.tsa-url}): proof from
 * outside the register that some data existed at a time. Used for PDF signatures and for renewing audit evidence.
 */
public interface TimestampService {

    boolean isConfigured();

    /** Where timestamps come from (the TSA URL), or empty when none is configured. */
    String authority();

    /**
     * A timestamp token (DER, a CMS ContentInfo) over {@code data}, already checked: status, nonce, message imprint, the
     * TSA's signature and, when trust anchors are configured, its certificate path.
     *
     * @throws CryptoException when no TSA is configured or its answer is not acceptable
     */
    byte[] timestamp(byte[] data);

    /**
     * Checks a stored token against {@code data}: the message imprint, and the TSA's signature by the certificate the
     * token carries (and its path to the configured trust anchors, when there are any). Works without a configured TSA.
     */
    Check check(byte[] data, byte[] token);

    /**
     * @param time      the time the TSA attests, when the token is readable
     * @param authority the subject of the TSA certificate, when the token is readable
     * @param problem   why the token does not hold for {@code data}, or null
     */
    record Check(Instant time, String authority, String problem) {

        public boolean valid() {
            return problem == null;
        }
    }
}
