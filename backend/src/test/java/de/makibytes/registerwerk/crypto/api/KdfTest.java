package de.makibytes.registerwerk.crypto.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Kdf")
class KdfTest {

    @Test
    @DisplayName("HKDF-SHA-384 gives what Node's hkdfSync gives for the relayer's KEK inputs (zama-relayer/test/kekProvider.test.ts pins the same hex)")
    void matchesTheRelayer() {
        byte[] key = Kdf.hkdfSha384("registerwerk/relayer-kek".getBytes(StandardCharsets.UTF_8),
                "master-key-1".getBytes(StandardCharsets.UTF_8),
                "AES-256 key-encryption key v2".getBytes(StandardCharsets.UTF_8), 32);

        assertThat(HexFormat.of().formatHex(key))
                .isEqualTo("38de06a9448e013fee8320ccb9812c688d76f00f7e090295c4f44fdba7476708");
    }

    @Test
    @DisplayName("the salt, the input and the info each change the output")
    void inputsMatter() {
        byte[] base = Kdf.hkdfSha384(new byte[] {1}, new byte[] {2}, new byte[] {3}, 32);
        assertThat(Kdf.hkdfSha384(new byte[] {9}, new byte[] {2}, new byte[] {3}, 32)).isNotEqualTo(base);
        assertThat(Kdf.hkdfSha384(new byte[] {1}, new byte[] {9}, new byte[] {3}, 32)).isNotEqualTo(base);
        assertThat(Kdf.hkdfSha384(new byte[] {1}, new byte[] {2}, new byte[] {9}, 32)).isNotEqualTo(base);
        assertThat(base).hasSize(32);
    }
}
