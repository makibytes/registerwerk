package de.makibytes.registerwerk.crypto.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Aead")
class AeadTest {

    private static final HexFormat HEX = HexFormat.of();

    @Test
    @DisplayName("AES-256-GCM matches McGrew/Viega test case 16 (key, nonce, AAD, plaintext -> ciphertext + tag)")
    void aesGcmKnownAnswer() {
        byte[] key = HEX.parseHex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308");
        byte[] nonce = HEX.parseHex("cafebabefacedbaddecaf888");
        byte[] aad = HEX.parseHex("feedfacedeadbeeffeedfacedeadbeefabaddad2");
        byte[] plaintext = HEX.parseHex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72"
                + "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39");
        String ciphertext = "522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa"
                + "8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662";
        String tag = "76fc6ece0f4e1768cddf8853bb2d551b";

        byte[] sealed = Aead.seal(AlgorithmId.AES_256_GCM, key, nonce, aad, plaintext);

        assertThat(HEX.formatHex(sealed)).isEqualTo(ciphertext + tag);
        assertThat(Aead.open(AlgorithmId.AES_256_GCM, key, nonce, aad, sealed)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("ChaCha20-Poly1305 matches RFC 8439 section 2.8.2")
    void chachaKnownAnswer() {
        byte[] key = new byte[32];
        for (int i = 0; i < 32; i++) {
            key[i] = (byte) (0x80 + i);
        }
        byte[] nonce = HEX.parseHex("070000004041424344454647");
        byte[] aad = HEX.parseHex("50515253c0c1c2c3c4c5c6c7");
        byte[] plaintext = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the "
                + "future, sunscreen would be it.").getBytes(StandardCharsets.US_ASCII);

        byte[] sealed = Aead.seal(AlgorithmId.CHACHA20_POLY1305, key, nonce, aad, plaintext);

        assertThat(HEX.formatHex(sealed)).startsWith("d31a8d34648e60db7b86afbc53ef7ec2");
        assertThat(HEX.formatHex(Arrays.copyOfRange(sealed, sealed.length - 16, sealed.length)))
                .isEqualTo("1ae10b594f09e26a7e902ecbd0600691");
        assertThat(Aead.open(AlgorithmId.CHACHA20_POLY1305, key, nonce, aad, sealed)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("a changed ciphertext, AAD, nonce or key does not open")
    void tamperingFails() {
        for (AlgorithmId algorithm : new AlgorithmId[] {AlgorithmId.AES_256_GCM, AlgorithmId.CHACHA20_POLY1305}) {
            byte[] key = new byte[32];
            byte[] nonce = new byte[12];
            byte[] aad = "row:1".getBytes(StandardCharsets.UTF_8);
            byte[] sealed = Aead.seal(algorithm, key, nonce, aad, "secret".getBytes(StandardCharsets.UTF_8));

            byte[] flipped = sealed.clone();
            flipped[0] ^= 1;
            assertThatThrownBy(() -> Aead.open(algorithm, key, nonce, aad, flipped)).isInstanceOf(CryptoException.class);
            assertThatThrownBy(() -> Aead.open(algorithm, key, nonce, "row:2".getBytes(StandardCharsets.UTF_8), sealed))
                    .isInstanceOf(CryptoException.class);
            byte[] otherNonce = new byte[12];
            otherNonce[0] = 1;
            assertThatThrownBy(() -> Aead.open(algorithm, key, otherNonce, aad, sealed)).isInstanceOf(CryptoException.class);
            byte[] otherKey = new byte[32];
            otherKey[0] = 1;
            assertThatThrownBy(() -> Aead.open(algorithm, otherKey, nonce, aad, sealed)).isInstanceOf(CryptoException.class);
        }
    }

    @Test
    @DisplayName("a wrong key or nonce size and a non-AEAD algorithm are refused before any cipher runs")
    void refusesBadInputs() {
        assertThatThrownBy(() -> Aead.seal(AlgorithmId.AES_256_GCM, new byte[16], new byte[12], new byte[0], new byte[1]))
                .isInstanceOf(CryptoException.class);
        assertThatThrownBy(() -> Aead.seal(AlgorithmId.AES_256_GCM, new byte[32], new byte[8], new byte[0], new byte[1]))
                .isInstanceOf(CryptoException.class);
        assertThatThrownBy(() -> Aead.seal(AlgorithmId.SHA_384, new byte[32], new byte[12], new byte[0], new byte[1]))
                .isInstanceOf(CryptoException.class);
        assertThat(Aead.supports(AlgorithmId.SHA_384)).isFalse();
    }
}
