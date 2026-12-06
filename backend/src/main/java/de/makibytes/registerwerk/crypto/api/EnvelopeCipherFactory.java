package de.makibytes.registerwerk.crypto.api;

/**
 * Hands out {@link EnvelopeCipher}s that follow the crypto policy: the AEAD new values use is the
 * {@code secret-at-rest} purpose's, and the format is the configured write format
 * ({@code registerwerk.crypto.envelope-write-format}). Take this instead of {@code new EnvelopeCipher(...)}.
 */
public interface EnvelopeCipherFactory {

    /** For small secrets in database columns (webhook, step-up, Travel Rule, secure links). */
    EnvelopeCipher forSecrets(KeyWrapper kek);

    /**
     * The AEAD new values of {@code purpose} are made with.
     *
     * @throws CryptoException when the policy declares it broken
     */
    AlgorithmId aead(CryptoPurpose purpose);

    /** True when a stored value of {@code purpose} may name {@code algorithm} and still be opened. */
    boolean accepts(CryptoPurpose purpose, AlgorithmId algorithm);

    /** The format new envelopes are written in. */
    EnvelopeCipher.Format writeFormat();

    /** The policy defaults (AES-256-GCM, enc:v2), for code that is built without a Spring context. */
    static EnvelopeCipherFactory defaults() {
        return new EnvelopeCipherFactory() {
            @Override
            public EnvelopeCipher forSecrets(KeyWrapper kek) {
                return new EnvelopeCipher(kek);
            }

            @Override
            public AlgorithmId aead(CryptoPurpose purpose) {
                return AlgorithmId.AES_256_GCM;
            }

            @Override
            public boolean accepts(CryptoPurpose purpose, AlgorithmId algorithm) {
                return algorithm == AlgorithmId.AES_256_GCM;
            }

            @Override
            public EnvelopeCipher.Format writeFormat() {
                return EnvelopeCipher.Format.V2;
            }
        };
    }
}
