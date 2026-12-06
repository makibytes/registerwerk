package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipher;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - envelope ciphers follow the policy")
class PolicyEnvelopeCipherFactoryTest {

    private static final KeyWrapper KEK = new KeyWrapper() {
        @Override public String name() { return "TEST"; }
        @Override public byte[] wrap(byte[] dek) { return dek.clone(); }
        @Override public byte[] unwrap(byte[] wrapped) { return wrapped.clone(); }
    };

    private static PolicyEnvelopeCipherFactory factory(CryptoProperties properties) {
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);
        return new PolicyEnvelopeCipherFactory(policy, properties, new CryptoMetrics(new SimpleMeterRegistry(), policy));
    }

    private static CryptoProperties.Purpose purpose(String produce, String... accept) {
        CryptoProperties.Purpose p = new CryptoProperties.Purpose();
        p.setProduce(produce);
        p.setAccept(List.of(accept));
        return p;
    }

    @Test
    @DisplayName("by default secrets are AES-256-GCM in enc:v2")
    void defaults() {
        PolicyEnvelopeCipherFactory f = factory(new CryptoProperties());
        EnvelopeCipher cipher = f.forSecrets(KEK);

        String stored = cipher.encrypt("s", "row:1");

        assertThat(stored).startsWith("enc:v2:");
        assertThat(cipher.describe(stored)).hasValueSatisfying(d -> assertThat(d.aead()).isEqualTo(AlgorithmId.AES_256_GCM));
        assertThat(f.writeFormat()).isEqualTo(EnvelopeCipher.Format.V2);
    }

    @Test
    @DisplayName("switching secret-at-rest to ChaCha20-Poly1305 is configuration: new values use it, old AES values still open")
    void switchCipherByConfiguration() {
        EnvelopeCipher before = factory(new CryptoProperties()).forSecrets(KEK);
        String old = before.encrypt("old", "row:1");

        CryptoProperties switched = new CryptoProperties();
        switched.setPurposes(Map.of("secret-at-rest", purpose("chacha20-poly1305")));
        EnvelopeCipher after = factory(switched).forSecrets(KEK);
        String fresh = after.encrypt("new", "row:2");

        assertThat(after.describe(fresh)).hasValueSatisfying(d -> assertThat(d.aead()).isEqualTo(AlgorithmId.CHACHA20_POLY1305));
        assertThat(after.decrypt(fresh, "row:2")).isEqualTo("new");
        assertThat(after.decrypt(old, "row:1")).isEqualTo("old");
    }

    @Test
    @DisplayName("an accept list without AES closes the door on old values once they are re-encrypted")
    void acceptListRetiresACipher() {
        String old = factory(new CryptoProperties()).forSecrets(KEK).encrypt("old", "row:1");

        CryptoProperties chachaOnly = new CryptoProperties();
        chachaOnly.setPurposes(Map.of("secret-at-rest", purpose("chacha20-poly1305", "chacha20-poly1305")));
        EnvelopeCipher cipher = factory(chachaOnly).forSecrets(KEK);

        assertThatThrownBy(() -> cipher.decrypt(old, "row:1")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a BROKEN cipher is refused for new values but old values stay readable so they can be re-encrypted")
    void brokenCipherCannotEncrypt() {
        String old = factory(new CryptoProperties()).forSecrets(KEK).encrypt("old", "row:1");

        CryptoProperties broken = new CryptoProperties();
        broken.setAlgorithmStates(Map.of("aes-256-gcm", "BROKEN"));
        PolicyEnvelopeCipherFactory f = factory(broken);
        EnvelopeCipher cipher = f.forSecrets(KEK);

        assertThatThrownBy(() -> cipher.encrypt("new", "row:2")).isInstanceOf(CryptoException.class)
                .hasMessageContaining("BROKEN");
        assertThat(cipher.decrypt(old, "row:1")).isEqualTo("old");
    }

    @Test
    @DisplayName("envelope-write-format selects the format, and anything else is a start-up error")
    void writeFormat() {
        CryptoProperties v1 = new CryptoProperties();
        v1.setEnvelopeWriteFormat("V1");
        assertThat(factory(v1).forSecrets(KEK).encrypt("s", "a")).startsWith("enc:v1:");

        CryptoProperties bad = new CryptoProperties();
        bad.setEnvelopeWriteFormat("v3");
        assertThatThrownBy(() -> factory(bad)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("envelope-write-format");
    }
}
