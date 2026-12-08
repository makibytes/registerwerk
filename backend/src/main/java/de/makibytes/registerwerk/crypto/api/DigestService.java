package de.makibytes.registerwerk.crypto.api;

/** Digests chosen by purpose. */
public interface DigestService {

    /** Hashes {@code data} with the algorithm the policy names for {@code purpose}. */
    ContentDigest digest(CryptoPurpose purpose, byte[] data);

    /** Raw digest bytes with the purpose's algorithm, for callers that embed the bytes themselves (hash chains). */
    byte[] hash(CryptoPurpose purpose, byte[] data);

    /**
     * Hashes with a named algorithm, whatever its state: for recomputing a digest made earlier. The caller decides,
     * through {@link CryptoPolicy#state}, what a digest in a weakened algorithm is still worth.
     *
     * @throws CryptoException for an algorithm that is not a digest or has no implementation
     */
    byte[] hashWith(AlgorithmId algorithm, byte[] data);

    /** The algorithm new digests of this purpose use. */
    AlgorithmId algorithm(CryptoPurpose purpose);

    /** Streaming form for large inputs. */
    Hasher hasher(CryptoPurpose purpose);

    /**
     * Compares {@code data} with a stored digest. The stored algorithm must be one the policy accepts for the
     * purpose, so a digest in a retired algorithm is {@link Match#ALGORITHM_NOT_ACCEPTED}, not a silent pass.
     */
    Match matches(CryptoPurpose purpose, byte[] data, String stored);

    enum Match {
        /** Same bytes, current format. */
        MATCH,
        /** Same bytes, but the stored value is the legacy untagged SHA-256: rewrite it tagged. */
        MATCH_LEGACY_FORMAT,
        MISMATCH,
        /** The stored digest is unreadable or uses an algorithm the policy does not accept for this purpose. */
        ALGORITHM_NOT_ACCEPTED;

        public boolean ok() {
            return this == MATCH || this == MATCH_LEGACY_FORMAT;
        }
    }

    interface Hasher {
        Hasher update(byte[] data);

        Hasher update(byte[] data, int offset, int length);

        ContentDigest finish();
    }
}
