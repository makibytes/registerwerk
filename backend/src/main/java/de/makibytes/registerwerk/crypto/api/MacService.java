package de.makibytes.registerwerk.crypto.api;

/** Message authentication chosen by purpose. The caller owns the key; the module owns the algorithm. */
public interface MacService {

    /** The algorithm new tags of this purpose use. */
    AlgorithmId algorithm(CryptoPurpose purpose);

    /** Tag with the purpose's algorithm. */
    byte[] mac(CryptoPurpose purpose, byte[] key, byte[] data);

    /**
     * Constant-time check of a tag made with {@code algorithm}. The algorithm must be one the policy accepts for the
     * purpose and must not be {@code BROKEN}.
     */
    boolean verify(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data, byte[] tag);
}
