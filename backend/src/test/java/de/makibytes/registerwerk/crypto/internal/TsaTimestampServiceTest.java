package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.TimestampService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("TsaTimestampService: timestamps from the register's TSA, and checks of stored tokens")
class TsaTimestampServiceTest {

    private static DocumentSigningProperties properties(String url) {
        DocumentSigningProperties properties = new DocumentSigningProperties();
        properties.setTsaUrl(url);
        return properties;
    }

    @Test
    @DisplayName("a token is checked against its data: other data, a foreign token and garbage are refused with a reason")
    void timestampAndCheck() throws Exception {
        TestPki pki = new TestPki(null);
        try (TestTsa tsa = new TestTsa(pki)) {
            TimestampService service = new TsaTimestampService(properties(tsa.url()));
            byte[] data = "renewal statement".getBytes(StandardCharsets.UTF_8);

            byte[] token = service.timestamp(data);

            assertThat(service.isConfigured()).isTrue();
            assertThat(service.authority()).isEqualTo(tsa.url());
            TimestampService.Check check = service.check(data, token);
            assertThat(check.valid()).as(check.problem()).isTrue();
            assertThat(check.time()).isNotNull();
            assertThat(check.authority()).contains("Test TSA");

            assertThat(service.check("other".getBytes(StandardCharsets.UTF_8), token).problem())
                    .contains("message imprint differs");
            assertThat(service.check(data, new byte[] {0x30, 0x03, 0x02, 0x01, 0x01}).problem())
                    .startsWith("not a timestamp token");
            byte[] tampered = token.clone();
            tampered[tampered.length - 5] ^= 0x01;
            assertThat(service.check(data, tampered).valid()).isFalse();
        }
    }

    @Test
    @DisplayName("without a TSA there are no new timestamps, but stored tokens can still be checked")
    void notConfigured() throws Exception {
        TestPki pki = new TestPki(null);
        byte[] data = "data".getBytes(StandardCharsets.UTF_8);
        byte[] token;
        try (TestTsa tsa = new TestTsa(pki)) {
            token = new TsaTimestampService(properties(tsa.url())).timestamp(data);
        }
        TimestampService service = new TsaTimestampService(properties(""));

        assertThat(service.isConfigured()).isFalse();
        assertThat(service.authority()).isEmpty();
        assertThatThrownBy(() -> service.timestamp(data)).isInstanceOf(CryptoException.class)
                .hasMessageContaining("registerwerk.docsig.tsa-url");
        assertThat(service.check(data, token).valid()).isTrue();
    }
}
