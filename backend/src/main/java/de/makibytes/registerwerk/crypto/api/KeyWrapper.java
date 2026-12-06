package de.makibytes.registerwerk.crypto.api;

import java.util.Optional;

/**
 * Wrap/unwrap contract of a key-encryption key (KEK): KMS or HSM in production, an environment key in development.
 * The wallet module's {@code KekProvider} extends it, so everything that wraps data keys - webhook and step-up
 * secrets, Travel Rule keys, wallet keystores - takes the platform KEK through this one type.
 */
public interface KeyWrapper {

    /** Human-readable name of the key provider; written into every envelope that provider wraps. */
    String name();

    byte[] wrap(byte[] plaintextDek);

    byte[] unwrap(byte[] wrappedDek);

    /**
     * Label of the key version that {@link #wrap} uses now, or empty when the provider does not expose
     * versions (then nothing is ever "on an old version" and no re-wrap is attempted).
     */
    default Optional<String> activeVersion() {
        return Optional.empty();
    }

    /** Label of the key version that wrapped {@code wrappedDek}; empty when it cannot be attributed. */
    default Optional<String> versionOf(byte[] wrappedDek) {
        return Optional.empty();
    }

    /**
     * Identifies the key a wrap uses now: the provider name and the active version, e.g. {@code AWS_KMS:arn:aws:kms:...}.
     * This is what is stored next to a ciphertext as its key id (capped to the 200 characters those columns hold).
     */
    default String keyId() {
        String id = name() + activeVersion().map(v -> ":" + v).orElse("");
        return id.length() <= 200 ? id : id.substring(0, 200);
    }

    /** Re-wraps a DEK under the active version. Default: unwrap then wrap; KMS providers may do it server side. */
    default byte[] rewrap(byte[] wrappedDek) {
        return wrap(unwrap(wrappedDek));
    }
}
