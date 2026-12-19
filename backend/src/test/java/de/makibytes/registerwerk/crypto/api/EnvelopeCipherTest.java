package de.makibytes.registerwerk.crypto.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("EnvelopeCipher")
class EnvelopeCipherTest {

    /** A KEK that wraps by XOR and reports a version, so framing and routing can be checked without a KMS. */
    private static KeyWrapper kek(String name, String version, int mask) {
        return new KeyWrapper() {
            @Override public String name() { return name; }
            @Override public Optional<String> activeVersion() { return Optional.of(version); }
            @Override public Optional<String> versionOf(byte[] wrapped) { return Optional.of(version); }
            @Override public byte[] wrap(byte[] dek) { return xor(dek); }
            @Override public byte[] unwrap(byte[] wrapped) { return xor(wrapped); }
            private byte[] xor(byte[] in) {
                byte[] out = in.clone();
                for (int i = 0; i < out.length; i++) out[i] ^= (byte) mask;
                return out;
            }
        };
    }

    private static final KeyWrapper KEK = kek("TEST-KEK", "v1", 0x33);

    private final EnvelopeCipher cipher = new EnvelopeCipher(KEK);
    private final EnvelopeCipher v1Writer = new EnvelopeCipher(KEK, () -> AlgorithmId.AES_256_GCM,
            a -> a == AlgorithmId.AES_256_GCM, EnvelopeCipher.Format.V1);

    @Test
    @DisplayName("round-trips as enc:v2 and binds the AAD")
    void roundTrip() {
        String stored = cipher.encrypt("JBSWY3DPEHPK3PXP", "totp-secret:u1");
        assertThat(stored).startsWith(EnvelopeCipher.PREFIX_V2);
        assertThat(cipher.decrypt(stored, "totp-secret:u1")).isEqualTo("JBSWY3DPEHPK3PXP");
        assertThatThrownBy(() -> cipher.decrypt(stored, "totp-secret:u2")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a v2 value says which AEAD and which KEK provider and version protect it")
    void v2IsSelfDescribing() {
        String stored = cipher.encrypt("s", "a");
        assertThat(cipher.describe(stored)).hasValueSatisfying(d -> {
            assertThat(d.format()).isEqualTo(EnvelopeCipher.Format.V2);
            assertThat(d.aead()).isEqualTo(AlgorithmId.AES_256_GCM);
            assertThat(d.kekProvider()).isEqualTo("TEST-KEK");
            assertThat(d.kekVersion()).isEqualTo("v1");
        });
    }

    @Test
    @DisplayName("enc:v1 values written before v2 stay readable, and a v2 reader reads both")
    void v1StaysReadable() {
        String legacy = v1Writer.encrypt("old secret", "row:1");
        assertThat(legacy).startsWith(EnvelopeCipher.PREFIX);
        assertThat(cipher.decrypt(legacy, "row:1")).isEqualTo("old secret");
        assertThat(cipher.describe(legacy)).hasValueSatisfying(d -> {
            assertThat(d.format()).isEqualTo(EnvelopeCipher.Format.V1);
            assertThat(d.aead()).isEqualTo(AlgorithmId.AES_256_GCM);
        });
    }

    @Test
    @DisplayName("the v1 layout is bit-for-bit what earlier builds wrote: u16 wrappedLen | wrapped | iv | ct+tag")
    void v1LayoutIsUnchanged() {
        String legacy = v1Writer.encrypt("old secret", "row:1");
        ByteBuffer in = ByteBuffer.wrap(Base64.getDecoder().decode(legacy.substring(EnvelopeCipher.PREFIX.length())));
        assertThat(in.getShort() & 0xFFFF).isEqualTo(32);
        assertThat(in.remaining()).isEqualTo(32 + 12 + "old secret".length() + 16);
    }

    @Test
    @DisplayName("ChaCha20-Poly1305 is chosen by the producer and recorded in the value")
    void otherAead() {
        EnvelopeCipher chacha = new EnvelopeCipher(KEK, () -> AlgorithmId.CHACHA20_POLY1305,
                a -> a == AlgorithmId.CHACHA20_POLY1305 || a == AlgorithmId.AES_256_GCM, EnvelopeCipher.Format.V2);
        String stored = chacha.encrypt("s3cret", "row:7");
        assertThat(chacha.describe(stored)).hasValueSatisfying(d ->
                assertThat(d.aead()).isEqualTo(AlgorithmId.CHACHA20_POLY1305));
        assertThat(chacha.decrypt(stored, "row:7")).isEqualTo("s3cret");
        // the AES-only deployment refuses it, with a message that names the cipher
        assertThatThrownBy(() -> cipher.decrypt(stored, "row:7")).hasMessageContaining("decryption failed")
                .hasRootCauseMessage("The value is encrypted with chacha20-poly1305, which this deployment does not accept for stored secrets");
    }

    @Test
    @DisplayName("enc:v1 cannot hold another cipher: writing one is refused instead of mislabelling it")
    void v1RefusesOtherCiphers() {
        EnvelopeCipher bad = new EnvelopeCipher(KEK, () -> AlgorithmId.CHACHA20_POLY1305, a -> true, EnvelopeCipher.Format.V1);
        assertThatThrownBy(() -> bad.encrypt("s", "a")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("enc:v2");
    }

    @Test
    @DisplayName("a v2 value naming an AEAD code this build does not know is refused")
    void unknownAeadCode() {
        String stored = cipher.encrypt("s", "a");
        byte[] raw = Base64.getDecoder().decode(stored.substring(EnvelopeCipher.PREFIX_V2.length()));
        raw[0] = 0x7F;
        raw[1] = 0x7F;
        String forged = EnvelopeCipher.PREFIX_V2 + Base64.getEncoder().encodeToString(raw);
        assertThatThrownBy(() -> cipher.decrypt(forged, "a")).isInstanceOf(IllegalStateException.class);
        assertThat(cipher.describe(forged)).isEmpty();
    }

    @Test
    @DisplayName("changing the AEAD code in the header makes decryption fail rather than switch ciphers")
    void swappedAeadCodeFails() {
        String stored = cipher.encrypt("s", "a");
        byte[] raw = Base64.getDecoder().decode(stored.substring(EnvelopeCipher.PREFIX_V2.length()));
        raw[0] = (byte) (AlgorithmId.CHACHA20_POLY1305.code() >> 8);
        raw[1] = (byte) AlgorithmId.CHACHA20_POLY1305.code();
        String forged = EnvelopeCipher.PREFIX_V2 + Base64.getEncoder().encodeToString(raw);
        EnvelopeCipher both = new EnvelopeCipher(KEK, () -> AlgorithmId.AES_256_GCM, a -> true, EnvelopeCipher.Format.V2);
        assertThatThrownBy(() -> both.decrypt(forged, "a")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("H14: a stored value without the enc: prefix is refused, never returned as a 'legacy plaintext' secret")
    void plaintextIsRefused() {
        assertThatThrownBy(() -> cipher.decrypt("JBSWY3DPEHPK3PXP", "totp-secret:u1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("", "totp-secret:u1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt(null, "totp-secret:u1")).isInstanceOf(IllegalStateException.class);
        assertThat(EnvelopeCipher.isEncrypted("enc:v1:AAAA")).isTrue();
        assertThat(EnvelopeCipher.isEncrypted("enc:v2:AAAA")).isTrue();
        assertThat(EnvelopeCipher.isEncrypted("enc:v3:AAAA")).isFalse();
    }

    @Test
    @DisplayName("re-wrapping converts v1 to v2 without decrypting the secret, and keeps the AAD binding")
    void rewrapConvertsFormat() {
        String legacy = v1Writer.encrypt("old secret", "row:1");
        assertThat(cipher.needsRewrap(legacy)).isTrue();

        String converted = cipher.rewrap(legacy);

        assertThat(converted).startsWith(EnvelopeCipher.PREFIX_V2);
        assertThat(cipher.decrypt(converted, "row:1")).isEqualTo("old secret");
        assertThatThrownBy(() -> cipher.decrypt(converted, "row:2")).isInstanceOf(IllegalStateException.class);
        assertThat(cipher.needsRewrap(converted)).isFalse();
    }

    @Test
    @DisplayName("while the write format is v1, a v1 value is current and v2 values are converted back")
    void rewrapFollowsWriteFormat() {
        String v2 = cipher.encrypt("s", "a");
        assertThat(v1Writer.needsRewrap(v2)).isFalse();   // same KEK version: nothing to do until it is asked for
        String legacy = v1Writer.encrypt("s", "a");
        assertThat(v1Writer.needsRewrap(legacy)).isFalse();
        assertThat(v1Writer.rewrap(v2)).startsWith(EnvelopeCipher.PREFIX);
    }

    @Test
    @DisplayName("a value on an older KEK version needs a re-wrap and carries the new version afterwards")
    void rewrapMovesKekVersion() {
        // same wrapping mask so the old wrap still opens; only the version label moves
        KeyWrapper oldKek = kek("TEST-KEK", "v1", 0x33);
        KeyWrapper newKek = new KeyWrapper() {
            @Override public String name() { return "TEST-KEK"; }
            @Override public Optional<String> activeVersion() { return Optional.of("v2"); }
            @Override public Optional<String> versionOf(byte[] wrapped) { return Optional.of("v1"); }
            @Override public byte[] wrap(byte[] dek) { return oldKek.wrap(dek); }
            @Override public byte[] unwrap(byte[] wrapped) { return oldKek.unwrap(wrapped); }
        };
        String stored = new EnvelopeCipher(oldKek).encrypt("s", "a");
        EnvelopeCipher rotated = new EnvelopeCipher(newKek);

        assertThat(rotated.needsRewrap(stored)).isTrue();
        String after = rotated.rewrap(stored);
        assertThat(rotated.describe(after)).hasValueSatisfying(d -> assertThat(d.kekVersion()).isEqualTo("v2"));
        assertThat(rotated.decrypt(after, "a")).isEqualTo("s");
    }

    @Test
    @DisplayName("a value that names another KEK provider is reported as foreign and cannot be re-wrapped by this one")
    void foreignProviderIsNamedNotGuessed() {
        String fromOther = new EnvelopeCipher(kek("ENV_VAR_KEK", "v1", 0x55)).encrypt("s", "a");
        // a KMS-style provider that claims every ciphertext is on its own key
        KeyWrapper kms = new KeyWrapper() {
            @Override public String name() { return "AWS_KMS"; }
            @Override public Optional<String> activeVersion() { return Optional.of("key-1"); }
            @Override public Optional<String> versionOf(byte[] wrapped) { return Optional.of("key-1"); }
            @Override public byte[] wrap(byte[] dek) {
                byte[] out = new byte[dek.length + 1];
                out[0] = 0x01;
                System.arraycopy(dek, 0, out, 1, dek.length);
                return out;
            }
            @Override public byte[] unwrap(byte[] wrapped) {
                if (wrapped.length == 0 || wrapped[0] != 0x01) {
                    throw new IllegalStateException("not a ciphertext of this key");
                }
                return java.util.Arrays.copyOfRange(wrapped, 1, wrapped.length);
            }
        };
        EnvelopeCipher cipher = new EnvelopeCipher(kms);

        assertThat(cipher.versionLabel(fromOther)).isEqualTo("foreign:ENV_VAR_KEK:v1");
        assertThat(cipher.needsRewrap(fromOther)).isTrue();
        assertThatThrownBy(() -> cipher.rewrap(fromOther)).isInstanceOf(IllegalStateException.class);
        assertThat(cipher.versionLabel(cipher.encrypt("s", "a"))).isEqualTo("key-1");
    }

    @Test
    @DisplayName("a re-wrap whose new wrapping does not unwrap to the same data key is refused")
    void rewrapVerifies() {
        KeyWrapper broken = new KeyWrapper() {
            @Override public String name() { return "BROKEN"; }
            @Override public byte[] wrap(byte[] dek) { return KEK.wrap(dek); }
            @Override public byte[] unwrap(byte[] wrapped) { return KEK.unwrap(wrapped); }
            @Override public byte[] rewrap(byte[] wrapped) { return new byte[32]; }
        };
        String stored = new EnvelopeCipher(KEK).encrypt("s", "a");
        assertThatThrownBy(() -> new EnvelopeCipher(broken).rewrap(stored)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not verify");
    }

    @Test
    @DisplayName("keyId names provider and version, and is capped to what the key-id columns hold")
    void keyIdFormat() {
        assertThat(KEK.keyId()).isEqualTo("TEST-KEK:v1");
        KeyWrapper long_ = kek("P", "x".repeat(300), 1);
        assertThat(long_.keyId()).hasSize(200);
        KeyWrapper unversioned = new KeyWrapper() {
            @Override public String name() { return "NONE"; }
            @Override public byte[] wrap(byte[] dek) { return dek; }
            @Override public byte[] unwrap(byte[] wrapped) { return wrapped; }
        };
        assertThat(unversioned.keyId()).isEqualTo("NONE");
        assertThat(new EnvelopeCipher(unversioned).versionLabel(new EnvelopeCipher(unversioned).encrypt("s", "a")))
                .isEqualTo("unversioned");
    }

    @Test
    @DisplayName("golden vector: a hand-framed enc:v2 value (fixed key, nonce, AAD) opens to its plaintext")
    void goldenVectorV2() {
        byte[] dek = new byte[32];
        for (int i = 0; i < 32; i++) dek[i] = (byte) i;
        byte[] nonce = new byte[12];
        for (int i = 0; i < 12; i++) nonce[i] = (byte) (0xA0 + i);
        byte[] sealed = Aead.seal(AlgorithmId.AES_256_GCM, dek, nonce, "row:golden".getBytes(StandardCharsets.UTF_8),
                "golden secret".getBytes(StandardCharsets.UTF_8));
        byte[] wrapped = KEK.wrap(dek);
        byte[] name = "TEST-KEK".getBytes(StandardCharsets.UTF_8);
        byte[] version = "v1".getBytes(StandardCharsets.UTF_8);
        ByteBuffer out = ByteBuffer.allocate(2 + 1 + name.length + 1 + version.length + 2 + wrapped.length + 1
                + nonce.length + sealed.length);
        out.putShort((short) 0x3001).put((byte) name.length).put(name).put((byte) version.length).put(version)
                .putShort((short) wrapped.length).put(wrapped).put((byte) nonce.length).put(nonce).put(sealed);
        String stored = "enc:v2:" + Base64.getEncoder().encodeToString(out.array());

        assertThat(cipher.decrypt(stored, "row:golden")).isEqualTo("golden secret");
        assertThat(cipher.describe(stored)).hasValueSatisfying(d -> {
            assertThat(d.kekProvider()).isEqualTo("TEST-KEK");
            assertThat(d.kekVersion()).isEqualTo("v1");
        });
    }
}
