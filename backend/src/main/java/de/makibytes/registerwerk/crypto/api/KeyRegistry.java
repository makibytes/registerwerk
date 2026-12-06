package de.makibytes.registerwerk.crypto.api;

import java.util.List;
import java.util.Optional;

/** Where the signature service finds keys. */
public interface KeyRegistry {

    /** The key new artefacts of {@code purpose} are signed with for {@code algorithm}. */
    Optional<SigningKey> activeSigningKey(CryptoPurpose purpose, AlgorithmId algorithm);

    /** The public key behind a key id used for {@code purpose}, whatever its state except PENDING. */
    Optional<VerifyingKey> verifyingKey(CryptoPurpose purpose, String kid);

    /**
     * Every key of {@code purpose} and {@code algorithm} that can verify (any state but PENDING), newest first. For
     * signatures that were made before they named their key: the verifier tries each.
     */
    List<VerifyingKey> verifyingKeys(CryptoPurpose purpose, AlgorithmId algorithm);
}
