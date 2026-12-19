package de.makibytes.registerwerk.chain.internal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ChaincacheTokenFactory")
class ChaincacheTokenFactoryTest {

    @Test
    @DisplayName("mints no token when no secret is configured")
    void bearerFor_noSecret_isEmpty() {
        ChaincacheTokenFactory factory = new ChaincacheTokenFactory("", "HS256");

        assertThat(factory.bearerFor("http://chaincache:8080")).isEmpty();
    }

    @Test
    @DisplayName("mints a token when a secret is configured")
    void bearerFor_withSecret_mintsToken() {
        ChaincacheTokenFactory factory = new ChaincacheTokenFactory("a-sufficiently-long-test-secret-value", "HS256");

        Optional<String> token = factory.bearerFor("http://chaincache:8080");

        assertThat(token).isPresent();
        assertThat(token.get()).isNotBlank();
        // A JWT is three base64url segments separated by dots (header.payload.signature).
        assertThat(token.get().split("\\.")).hasSize(3);
    }

    @Test
    @DisplayName("the algorithm is configurable; the token header says which one it was signed with")
    void bearerFor_algorithmIsConfigurable() {
        String hs512 = "a-chaincache-secret-for-hs512-that-is-at-least-sixty-four-bytes-long!!";
        for (String algorithm : new String[]{"HS256", "HS384", "hs512"}) {
            String token = new ChaincacheTokenFactory(hs512, algorithm).bearerFor("http://chaincache:8080").orElseThrow();
            String header = new String(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[0]),
                    java.nio.charset.StandardCharsets.UTF_8);

            assertThat(header).contains("\"alg\":\"" + algorithm.toUpperCase() + "\"");
        }
    }

    @Test
    @DisplayName("an unknown algorithm or a key too short for it is refused at start-up, not at the first probe")
    void misconfigurationFailsFast() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ChaincacheTokenFactory("x".repeat(40), "RS256"))
                .hasMessageContaining("HS256, HS384 or HS512");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ChaincacheTokenFactory("x".repeat(40), "HS512"))
                .hasMessageContaining("at least 64 bytes");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ChaincacheTokenFactory("x".repeat(20), "HS256"))
                .hasMessageContaining("at least 32 bytes");
    }

    @Test
    @DisplayName("returns the same cached token on repeated calls within the TTL")
    void bearerFor_repeatedCalls_returnsCachedToken() {
        ChaincacheTokenFactory factory = new ChaincacheTokenFactory("a-sufficiently-long-test-secret-value", "HS256");

        String first = factory.bearerFor("http://chaincache:8080").orElseThrow();
        String second = factory.bearerFor("http://chaincache:8080").orElseThrow();

        assertThat(second).isEqualTo(first);
    }
}
