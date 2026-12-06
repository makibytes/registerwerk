package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.ContentDigest;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DigestService.Match;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - digests and MACs by purpose")
class DigestAndMacServiceTest {

    private static final byte[] ABC = "abc".getBytes(StandardCharsets.US_ASCII);
    private static final String SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static JcaDigestService digests(CryptoProperties properties) {
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);
        return new JcaDigestService(policy, new CryptoMetrics(new SimpleMeterRegistry(), policy));
    }

    private static JcaMacService macs(CryptoProperties properties) {
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);
        return new JcaMacService(policy, new CryptoMetrics(new SimpleMeterRegistry(), policy));
    }

    @Test
    @DisplayName("a digest names its algorithm and matches the FIPS 180 test vector")
    void taggedDigest() {
        ContentDigest digest = digests(new CryptoProperties()).digest(CryptoPurpose.CONTENT_DIGEST, ABC);

        assertThat(digest.format()).isEqualTo("sha256:" + SHA256_ABC);
        assertThat(ContentDigest.parse(digest.format())).get().extracting(ContentDigest::algorithm).isEqualTo(AlgorithmId.SHA_256);
        assertThat(HexFormat.of().formatHex(digests(new CryptoProperties()).hash(CryptoPurpose.AUDIT_HASH, ABC)))
                .as("audit hash is SHA-384").startsWith("cb00753f45a35e8bb5a03d699ac65007272c32ab0eded163");
    }

    @Test
    @DisplayName("a stored digest is checked, legacy bare hex is read as SHA-256 and flagged for rewriting")
    void matching() {
        JcaDigestService service = digests(new CryptoProperties());

        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, "sha256:" + SHA256_ABC)).isEqualTo(Match.MATCH);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, SHA256_ABC)).isEqualTo(Match.MATCH_LEGACY_FORMAT);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, "0x" + SHA256_ABC)).isEqualTo(Match.MATCH_LEGACY_FORMAT);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, "abd".getBytes(), "sha256:" + SHA256_ABC)).isEqualTo(Match.MISMATCH);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, "garbage")).isEqualTo(Match.ALGORITHM_NOT_ACCEPTED);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, null)).isEqualTo(Match.ALGORITHM_NOT_ACCEPTED);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, "sha256:zz")).isEqualTo(Match.ALGORITHM_NOT_ACCEPTED);
        assertThat(Match.MATCH_LEGACY_FORMAT.ok()).isTrue();
        assertThat(Match.MISMATCH.ok()).isFalse();
    }

    @Test
    @DisplayName("a digest in an algorithm the policy does not accept for the purpose is not a pass")
    void unacceptedAlgorithm() {
        JcaDigestService service = digests(new CryptoProperties());
        String sha3 = new ContentDigest(AlgorithmId.SHA3_256, java.security.MessageDigest.isEqual(ABC, ABC)
                ? sha3(ABC) : new byte[32]).format();

        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, sha3)).isEqualTo(Match.ALGORITHM_NOT_ACCEPTED);
    }

    private static byte[] sha3(byte[] data) {
        try {
            return java.security.MessageDigest.getInstance("SHA3-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("BROKEN: no new digests with it, and old ones with it are not accepted")
    void brokenDigest() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("sha256", "BROKEN");
        JcaDigestService service = digests(properties);

        assertThatThrownBy(() -> service.digest(CryptoPurpose.CONTENT_DIGEST, ABC)).isInstanceOf(CryptoException.class);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, "sha256:" + SHA256_ABC))
                .isEqualTo(Match.ALGORITHM_NOT_ACCEPTED);
    }

    @Test
    @DisplayName("moving the digest to SHA-384 keeps the SHA-256 digests already stored verifiable")
    void digestMigration() {
        CryptoProperties properties = new CryptoProperties();
        var purpose = new CryptoProperties.Purpose();
        purpose.setProduce("sha384");
        purpose.setAccept(List.of("sha256", "sha384"));
        properties.getPurposes().put("content-digest", purpose);
        JcaDigestService service = digests(properties);

        assertThat(service.digest(CryptoPurpose.CONTENT_DIGEST, ABC).algorithm()).isEqualTo(AlgorithmId.SHA_384);
        assertThat(service.matches(CryptoPurpose.CONTENT_DIGEST, ABC, "sha256:" + SHA256_ABC)).isEqualTo(Match.MATCH);
    }

    @Test
    @DisplayName("the streaming hasher equals the one-shot digest")
    void streaming() {
        JcaDigestService service = digests(new CryptoProperties());

        ContentDigest streamed = service.hasher(CryptoPurpose.CONTENT_DIGEST).update(new byte[]{'a'}).update(ABC, 1, 2).finish();

        assertThat(streamed).isEqualTo(service.digest(CryptoPurpose.CONTENT_DIGEST, ABC));
    }

    @Test
    @DisplayName("HMAC matches the RFC 4231 test vectors, and verification is by accepted algorithm")
    void hmacVectors() {
        byte[] key = "Jefe".getBytes(StandardCharsets.US_ASCII);
        byte[] data = "what do ya want for nothing?".getBytes(StandardCharsets.US_ASCII);
        JcaMacService service = macs(new CryptoProperties());

        byte[] sha512 = service.mac(CryptoPurpose.SESSION_TOKEN, key, data);
        assertThat(HexFormat.of().formatHex(sha512)).isEqualTo("164b7a7bfcf819e2e395fbe73b56e0a387bd64222e831fd610270cd7ea250554"
                + "9758bf75c05a994a6d034f65f8f0e6fdcaeab1a34d4a6b4b636e070a38bce737");
        byte[] sha256 = service.mac(CryptoPurpose.WEBHOOK_MAC, key, data);
        assertThat(HexFormat.of().formatHex(sha256))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");

        assertThat(service.verify(CryptoPurpose.WEBHOOK_MAC, AlgorithmId.HMAC_SHA256, key, data, sha256)).isTrue();
        assertThat(service.verify(CryptoPurpose.WEBHOOK_MAC, AlgorithmId.HMAC_SHA256, "x".getBytes(), data, sha256)).isFalse();
        assertThat(service.verify(CryptoPurpose.WEBHOOK_MAC, AlgorithmId.HMAC_SHA512, key, data, sha512))
                .as("HMAC-SHA512 is not an accepted algorithm for webhooks").isFalse();
    }

    @Test
    @DisplayName("BROKEN HMAC: no new tags and existing ones are not accepted")
    void brokenMac() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("hmac-sha256", "BROKEN");
        JcaMacService service = macs(properties);

        assertThatThrownBy(() -> service.mac(CryptoPurpose.WEBHOOK_MAC, new byte[]{1}, ABC)).isInstanceOf(CryptoException.class);
        assertThat(service.verify(CryptoPurpose.WEBHOOK_MAC, AlgorithmId.HMAC_SHA256, new byte[]{1}, ABC, new byte[32])).isFalse();
    }
}
