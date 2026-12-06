package de.makibytes.registerwerk.crypto.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("TOTP on the MAC service")
class TotpTest {

    private static final byte[] SHA1_KEY = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SHA256_KEY = "12345678901234567890123456789012".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SHA512_KEY =
            "1234567890123456789012345678901234567890123456789012345678901234".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("RFC 6238 appendix B: the codes at T=59 s (time step 1), shortened to six digits, for all three hashes")
    void rfc6238Vectors() {
        MacService macs = MacService.defaults();

        assertThat(Totp.code(macs, AlgorithmId.HMAC_SHA1, SHA1_KEY, 1)).isEqualTo("287082");        // 94287082
        assertThat(Totp.code(macs, AlgorithmId.HMAC_SHA256, SHA256_KEY, 1)).isEqualTo("119246");    // 46119246
        assertThat(Totp.code(macs, AlgorithmId.HMAC_SHA512, SHA512_KEY, 1)).isEqualTo("693936");    // 90693936
        // and a later one of the table, T=1111111109 (step 37037036)
        assertThat(Totp.code(macs, AlgorithmId.HMAC_SHA1, SHA1_KEY, 37037036L)).isEqualTo("081804"); // 07081804
    }

    @Test
    @DisplayName("only the three hashes authenticator apps know can be enrolled, and a row without a name is SHA-1")
    void names() {
        assertThat(Totp.uriName(AlgorithmId.HMAC_SHA1)).contains("SHA1");
        assertThat(Totp.uriName(AlgorithmId.HMAC_SHA256)).contains("SHA256");
        assertThat(Totp.uriName(AlgorithmId.HMAC_SHA512)).contains("SHA512");
        assertThat(Totp.uriName(AlgorithmId.HMAC_SHA384)).isEmpty();

        assertThat(Totp.enrolled(null)).isEqualTo(AlgorithmId.HMAC_SHA1);
        assertThat(Totp.enrolled("")).isEqualTo(AlgorithmId.HMAC_SHA1);
        assertThat(Totp.enrolled("hmac-sha256")).isEqualTo(AlgorithmId.HMAC_SHA256);
        assertThatThrownBy(() -> Totp.enrolled("hmac-sha384")).isInstanceOf(CryptoException.class);
        assertThatThrownBy(() -> Totp.enrolled("rot13")).isInstanceOf(CryptoException.class);
    }

    @Test
    @DisplayName("without the TOTP purpose the default policy refuses HMAC-SHA-1")
    void sha1OnlyForTotp() {
        MacService macs = MacService.defaults();

        assertThatThrownBy(() -> macs.mac(CryptoPurpose.WEBHOOK_MAC, AlgorithmId.HMAC_SHA1, SHA1_KEY, new byte[1]))
                .isInstanceOf(CryptoException.class);
        assertThat(macs.algorithm(CryptoPurpose.TOTP)).isEqualTo(AlgorithmId.HMAC_SHA1);
    }
}
