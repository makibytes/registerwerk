package de.makibytes.registerwerk.crypto.api;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Envelope encryption for small secrets stored in a database column. Each value gets its own random 256-bit data key
 * (DEK), wrapped by a key-encryption key through {@link KeyWrapper} (KMS/HSM in production, an environment key in
 * dev). The value is encrypted with an AEAD ({@link Aead}) under a random nonce and a caller-supplied AAD, so a
 * ciphertext cannot be moved onto another row (webhook subscription, user, ...).
 *
 * <h2>Stored forms</h2>
 * <ul>
 *   <li>{@code enc:v1:} + base64({@code u16 wrappedDekLen | wrappedDek | iv | ciphertext+tag}) - AES-256-GCM, nothing
 *       else named. Written until every node can read v2; always readable.</li>
 *   <li>{@code enc:v2:} + base64({@code u16 aeadCode | u8 kekNameLen | kekName | u8 kekVersionLen | kekVersion |
 *       u16 wrappedDekLen | wrappedDek | u8 ivLen | iv | ciphertext+tag}) - the value says which AEAD protects it and
 *       which KEK provider and version wrapped its data key. The AAD is the caller's, exactly as in v1, so a value moves
 *       from v1 to v2 by re-framing alone, without decrypting it ({@link #rewrap}).</li>
 * </ul>
 * The header's AEAD code and KEK labels are not part of what the tag authenticates: a changed code only makes
 * decryption fail, and the labels only route (the KEK provider's own unwrap still has to succeed).
 */
public final class EnvelopeCipher {

    /** The v1 prefix; v1 values stay readable for ever. */
    public static final String PREFIX = "enc:v1:";
    public static final String PREFIX_V2 = "enc:v2:";

    public enum Format { V1, V2 }

    /** What a stored value says about itself, without decrypting it. */
    public record Description(Format format, AlgorithmId aead, String kekProvider, String kekVersion) { }

    private final KeyWrapper keyWrapper;
    private final Supplier<AlgorithmId> producer;
    private final Predicate<AlgorithmId> accepted;
    private final Format writeFormat;
    private final SecureRandom random = new SecureRandom();

    /** AES-256-GCM, written as v2. */
    public EnvelopeCipher(KeyWrapper keyWrapper) {
        this(keyWrapper, () -> AlgorithmId.AES_256_GCM, algorithm -> algorithm == AlgorithmId.AES_256_GCM, Format.V2);
    }

    /**
     * @param producer    the AEAD new values are encrypted with (the crypto policy's choice)
     * @param accepted    the AEADs a stored value may name and still be opened
     * @param writeFormat the format new values are written in
     */
    public EnvelopeCipher(KeyWrapper keyWrapper, Supplier<AlgorithmId> producer, Predicate<AlgorithmId> accepted,
                          Format writeFormat) {
        this.keyWrapper = keyWrapper;
        this.producer = producer;
        this.accepted = accepted;
        this.writeFormat = writeFormat;
    }

    public static boolean isEncrypted(String stored) {
        return stored != null && (stored.startsWith(PREFIX) || stored.startsWith(PREFIX_V2));
    }

    public String encrypt(String plaintext, String aad) {
        AlgorithmId aead = producer.get();
        if (writeFormat == Format.V1 && aead != AlgorithmId.AES_256_GCM) {
            throw new IllegalStateException("enc:v1 values can only hold aes-256-gcm, not " + aead.id()
                    + "; write enc:v2 (registerwerk.crypto.envelope-write-format=v2)");
        }
        byte[] dek = new byte[Aead.KEY_BYTES];
        random.nextBytes(dek);
        try {
            byte[] iv = new byte[Aead.NONCE_BYTES];
            random.nextBytes(iv);
            byte[] ciphertext = Aead.seal(aead, dek, iv, aad.getBytes(StandardCharsets.UTF_8),
                    plaintext.getBytes(StandardCharsets.UTF_8));
            return frame(writeFormat, aead, keyWrapper.name(), keyWrapper.activeVersion().orElse(""),
                    keyWrapper.wrap(dek), iv, ciphertext);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Envelope encryption failed", e);
        } finally {
            Arrays.fill(dek, (byte) 0);
        }
    }

    /**
     * Decrypts a stored value. A value without the {@code enc:} prefix is <em>refused</em>: it is either
     * corruption or a secret still sitting in plaintext, and silently accepting it would keep a plaintext
     * column working forever (H14). Backfilling a column that predates the envelope is the job of a
     * dedicated startup migration that reads the raw value itself, not of the read path.
     *
     * @throws IllegalStateException when {@code stored} is not an envelope value or does not decrypt
     */
    public String decrypt(String stored, String aad) {
        if (!isEncrypted(stored)) {
            throw new IllegalStateException(
                    "Stored value is not envelope-encrypted (no '" + PREFIX + "' or '" + PREFIX_V2
                            + "' prefix); refusing to use it as a secret");
        }
        return openEnvelope(stored, aad);
    }

    /**
     * Like {@link #decrypt} but returns a value without the {@code enc:} prefix unchanged. Only for a column
     * that still has a documented, startup-migrated plaintext backfill window (webhook signing secrets);
     * every new user of this class calls {@link #decrypt}.
     */
    public String decryptAllowingLegacyPlaintext(String stored, String aad) {
        return isEncrypted(stored) ? openEnvelope(stored, aad) : stored;
    }

    /** What the value says about itself; empty when it is not an envelope or its header is unreadable. */
    public Optional<Description> describe(String stored) {
        try {
            Parsed p = parse(stored);
            return Optional.of(new Description(p.format(), p.aead(), p.kekName(), p.kekVersion()));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Label of the KEK version that wrapped this value's data key, {@code "unknown"} when it cannot be told. A v2
     * value that names another KEK provider than the configured one is labelled {@code foreign:<provider>[:<version>]}
     * without asking the provider: a KMS client would say "my key" for any ciphertext it is handed, and such a value
     * cannot be opened here until the provider it names is configured again.
     */
    public String versionLabel(String stored) {
        if (keyWrapper.activeVersion().isEmpty()) {
            return "unversioned";
        }
        try {
            Parsed p = parse(stored);
            if (p.format() == Format.V2 && !p.kekName().isEmpty() && !p.kekName().equals(keyWrapper.name())) {
                return "foreign:" + p.kekName() + (p.kekVersion().isEmpty() ? "" : ":" + p.kekVersion());
            }
            return keyWrapper.versionOf(p.wrapped()).orElse("unknown");
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    /**
     * True when the value should be re-framed or re-wrapped: the provider exposes versions and this value's data key
     * is not on the active one, or the value is still v1 and new values are written as v2.
     */
    public boolean needsRewrap(String stored) {
        if (writeFormat == Format.V2 && stored != null && stored.startsWith(PREFIX)) {
            return true;
        }
        Optional<String> active = keyWrapper.activeVersion();
        return active.isPresent() && !active.get().equals(versionLabel(stored));
    }

    /**
     * Re-wraps only the data key under the active KEK version and writes the value in the current format; IV,
     * ciphertext and AAD binding are untouched, so the secret itself is never decrypted or exposed. The new wrapping
     * is verified (it must unwrap to the same data key) before the value is returned.
     *
     * @throws IllegalStateException when the old wrapping cannot be opened or the new one does not verify
     */
    public String rewrap(String stored) {
        byte[] oldDek = null;
        byte[] newDek = null;
        try {
            Parsed p = parse(stored);
            oldDek = keyWrapper.unwrap(p.wrapped());
            byte[] rewrapped = keyWrapper.rewrap(p.wrapped());
            newDek = keyWrapper.unwrap(rewrapped);
            if (!java.security.MessageDigest.isEqual(oldDek, newDek) || rewrapped.length > 0xFFFF) {
                throw new IllegalStateException("Re-wrapped data key does not verify");
            }
            return frame(writeFormat, p.aead(), keyWrapper.name(), keyWrapper.activeVersion().orElse(""), rewrapped,
                    p.iv(), p.ciphertext());
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Envelope re-wrap failed", e);
        } finally {
            if (oldDek != null) {
                Arrays.fill(oldDek, (byte) 0);
            }
            if (newDek != null) {
                Arrays.fill(newDek, (byte) 0);
            }
        }
    }

    // ── framing ──────────────────────────────────────────────────────────────────────────────────────────

    private record Parsed(Format format, AlgorithmId aead, String kekName, String kekVersion, byte[] wrapped,
                          byte[] iv, byte[] ciphertext) { }

    private static String frame(Format format, AlgorithmId aead, String kekName, String kekVersion, byte[] wrapped,
                                byte[] iv, byte[] ciphertext) {
        if (wrapped.length > 0xFFFF) {
            throw new IllegalStateException("Wrapped data key too large");
        }
        if (format == Format.V1) {
            ByteBuffer out = ByteBuffer.allocate(2 + wrapped.length + iv.length + ciphertext.length);
            out.putShort((short) wrapped.length).put(wrapped).put(iv).put(ciphertext);
            return PREFIX + Base64.getEncoder().encodeToString(out.array());
        }
        byte[] name = bounded(kekName);
        byte[] version = bounded(kekVersion);
        ByteBuffer out = ByteBuffer.allocate(2 + 1 + name.length + 1 + version.length + 2 + wrapped.length + 1
                + iv.length + ciphertext.length);
        out.putShort((short) aead.code()).put((byte) name.length).put(name).put((byte) version.length).put(version)
                .putShort((short) wrapped.length).put(wrapped).put((byte) iv.length).put(iv).put(ciphertext);
        return PREFIX_V2 + Base64.getEncoder().encodeToString(out.array());
    }

    /** Labels are informative; one that does not fit a byte of length is cut, never an error. */
    private static byte[] bounded(String label) {
        byte[] bytes = (label == null ? "" : label).getBytes(StandardCharsets.UTF_8);
        return bytes.length <= 255 ? bytes : Arrays.copyOf(bytes, 255);
    }

    private static Parsed parse(String stored) {
        boolean v2 = stored.startsWith(PREFIX_V2);
        if (!v2 && !stored.startsWith(PREFIX)) {
            throw new IllegalStateException("not an envelope value");
        }
        ByteBuffer in = ByteBuffer.wrap(Base64.getDecoder().decode(stored.substring((v2 ? PREFIX_V2 : PREFIX).length())));
        if (!v2) {
            byte[] wrapped = new byte[in.getShort() & 0xFFFF];
            in.get(wrapped);
            byte[] iv = new byte[Aead.NONCE_BYTES];
            in.get(iv);
            byte[] ct = new byte[in.remaining()];
            in.get(ct);
            return new Parsed(Format.V1, AlgorithmId.AES_256_GCM, "", "", wrapped, iv, ct);
        }
        int code = in.getShort() & 0xFFFF;
        AlgorithmId aead = AlgorithmId.byCode(code).filter(a -> a.kind() == AlgorithmId.Kind.AEAD).orElseThrow(() ->
                new IllegalStateException("The value names AEAD code 0x" + Integer.toHexString(code)
                        + ", which this build does not know"));
        String kekName = new String(take(in, in.get() & 0xFF), StandardCharsets.UTF_8);
        String kekVersion = new String(take(in, in.get() & 0xFF), StandardCharsets.UTF_8);
        byte[] wrapped = take(in, in.getShort() & 0xFFFF);
        byte[] iv = take(in, in.get() & 0xFF);
        byte[] ct = new byte[in.remaining()];
        in.get(ct);
        return new Parsed(Format.V2, aead, kekName, kekVersion, wrapped, iv, ct);
    }

    private static byte[] take(ByteBuffer in, int length) {
        byte[] out = new byte[length];
        in.get(out);
        return out;
    }

    private String openEnvelope(String stored, String aad) {
        byte[] dek = null;
        try {
            Parsed p = parse(stored);
            if (!Aead.supports(p.aead()) || !accepted.test(p.aead())) {
                throw new IllegalStateException("The value is encrypted with " + p.aead().id()
                        + ", which this deployment does not accept for stored secrets");
            }
            dek = keyWrapper.unwrap(p.wrapped());
            return new String(Aead.open(p.aead(), dek, p.iv(), aad.getBytes(StandardCharsets.UTF_8), p.ciphertext()),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Envelope decryption failed", e);
        } finally {
            if (dek != null) {
                Arrays.fill(dek, (byte) 0);
            }
        }
    }
}
