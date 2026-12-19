package de.makibytes.registerwerk.crypto.api;

/** Message authentication chosen by purpose. The caller owns the key; the module owns the algorithm. */
public interface MacService {

    /** The algorithm new tags of this purpose use. */
    AlgorithmId algorithm(CryptoPurpose purpose);

    /** Tag with the purpose's algorithm. */
    byte[] mac(CryptoPurpose purpose, byte[] key, byte[] data);

    /**
     * Tag with an explicit algorithm, for a value that was enrolled under one (a TOTP secret keeps the algorithm it was
     * enrolled with). The algorithm must be one the policy accepts for the purpose and must not be {@code BROKEN}.
     */
    byte[] mac(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data);

    /**
     * Constant-time check of a tag made with {@code algorithm}. The algorithm must be one the policy accepts for the
     * purpose and must not be {@code BROKEN}.
     */
    boolean verify(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data, byte[] tag);

    /**
     * The policy defaults without a Spring context: HMAC-SHA-256 for everything else, no metrics, no
     * algorithm states (HMAC-SHA-1 for TOTP). For tests and for static helpers that only describe what a peer computes.
     */
    static MacService defaults() {
        return new MacService() {
            @Override
            public AlgorithmId algorithm(CryptoPurpose purpose) {
                return purpose == CryptoPurpose.TOTP ? AlgorithmId.HMAC_SHA1 : AlgorithmId.HMAC_SHA256;
            }

            @Override
            public byte[] mac(CryptoPurpose purpose, byte[] key, byte[] data) {
                return compute(algorithm(purpose), key, data);
            }

            @Override
            public byte[] mac(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data) {
                if (!usable(purpose, algorithm)) {
                    throw new CryptoException(purpose + " does not accept " + algorithm);
                }
                return compute(algorithm, key, data);
            }

            @Override
            public boolean verify(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data, byte[] tag) {
                return usable(purpose, algorithm)
                        && java.security.MessageDigest.isEqual(compute(algorithm, key, data), tag);
            }

            /** HMAC-SHA-1 only where the default policy has it: the TOTP factor, which authenticator apps fix to it. */
            private boolean usable(CryptoPurpose purpose, AlgorithmId algorithm) {
                return algorithm.kind() == AlgorithmId.Kind.MAC
                        && (algorithm != AlgorithmId.HMAC_SHA1 || purpose == CryptoPurpose.TOTP);
            }

            private byte[] compute(AlgorithmId algorithm, byte[] key, byte[] data) {
                try {
                    javax.crypto.Mac mac = javax.crypto.Mac.getInstance(algorithm.jcaName());
                    mac.init(new javax.crypto.spec.SecretKeySpec(key, algorithm.jcaName()));
                    return mac.doFinal(data);
                } catch (java.security.GeneralSecurityException e) {
                    throw new CryptoException(algorithm + " failed", e);
                }
            }
        };
    }
}
