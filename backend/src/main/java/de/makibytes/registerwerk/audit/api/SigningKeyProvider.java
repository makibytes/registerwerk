package de.makibytes.registerwerk.audit.api;

import java.time.Instant;

/**
 * Port for the audit trail's signing keys (external chain-of-custody anchor).
 *
 * <p>Without it, the hash chain's tamper-evidence rests on database access control alone: anyone who can
 * rewrite {@code audit_event} (disable the WORM trigger, edit rows, restore an altered backup) can also
 * recompute a self-consistent chain. A signature by a key that is never stored in the same database closes
 * that gap.
 *
 * <p>Signatures are <b>hybrid</b>: Ed25519 and ML-DSA-65 (FIPS 204) over the same bytes, and both must
 * verify. A forger then has to break the classical and the post-quantum scheme; audit evidence has to
 * stay trustworthy for years, past the point where Ed25519 alone may be forgeable. Rows written before
 * hybrid signing carry an Ed25519 signature only and are checked with {@link #verifyEd25519}.
 *
 * <p>Providers: {@code GCP_KMS} and {@code AWS_KMS} (both offer both algorithms; Azure Key Vault offers
 * neither), and {@code ENV_VAR} for development. Disabled by default, but production mode requires one.
 */
public interface SigningKeyProvider {

    /** Both public keys as X.509 SubjectPublicKeyInfo (DER), for verification outside this application. */
    record PublicKeys(byte[] ed25519, byte[] mlDsa65) {}

    /** Human-readable name logged at startup and written into signed exports. */
    String name();

    /**
     * True for a provider whose private keys are derivable from configuration (the seed-based development
     * provider). Production mode refuses it: whoever can read the configuration can sign, so it is no external
     * anchor.
     */
    default boolean developmentOnly() {
        return false;
    }

    /** Where the keys live: the crypto registry's provider name ({@code AWS_KMS}, {@code GCP_KMS}, {@code ENV}). */
    default String custody() {
        return "ENV";
    }

    /** Reference of the Ed25519 key (a KMS key id or version name); registered as the key's {@code key_ref}. */
    default String ed25519KeyReference() {
        return "env:ed25519";
    }

    /** Reference of the ML-DSA-65 key. */
    default String mlDsa65KeyReference() {
        return "env:ml-dsa-65";
    }

    /** The hybrid signature of {@code data}: see {@code HybridSignature} for its encoding. */
    byte[] sign(byte[] data);

    PublicKeys publicKeys();

    /** True only if {@code signature} is a hybrid signature and both of its signatures verify. */
    boolean verify(byte[] data, byte[] signature);

    /** Verifies an Ed25519-only signature of a row or anchor written before hybrid signing. */
    boolean verifyEd25519(byte[] data, byte[] signature);

    /**
     * When the oldest of the active signing keys was created, backing the
     * {@code registerwerk_audit_signing_key_age_seconds} gauge. KMS providers report the key's real
     * creation time; the development provider has none and reports the JVM's start.
     */
    Instant createdAt();
}
