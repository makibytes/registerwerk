package de.makibytes.registerwerk.crypto.internal;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - start-up check")
class CryptoReadinessCheckTest {

    private static CryptoReadinessCheck check(CryptoProperties properties, boolean production) {
        MockEnvironment environment = new MockEnvironment().withProperty("registerwerk.production-mode", String.valueOf(production));
        return new CryptoReadinessCheck(new ConfiguredCryptoPolicy(properties), environment, new SimpleMeterRegistry());
    }

    private static CryptoProperties classicalOnlyAuditRows() {
        CryptoProperties properties = new CryptoProperties();
        CryptoProperties.Purpose purpose = new CryptoProperties.Purpose();
        purpose.setProduce("ed25519");
        purpose.setMinUnbrokenPqLegs(0);
        properties.getPurposes().put("audit-row", purpose);
        return properties;
    }

    @Test
    @DisplayName("the default policy starts in production mode")
    void defaultsStart() {
        assertThatCode(() -> check(new CryptoProperties(), true).run(null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("production mode refuses a classical-only audit policy and names the purpose")
    void productionRefuses() {
        assertThatThrownBy(() -> check(classicalOnlyAuditRows(), true).run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CRYPTO:").hasMessageContaining("audit-row").hasMessageContaining("quantum-resistant");
    }

    @Test
    @DisplayName("outside production the same policy only logs")
    void developmentWarns() {
        assertThatCode(() -> check(classicalOnlyAuditRows(), false).run(null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("declaring the chains' own algorithms BROKEN does not stop a production start-up")
    void emergencySwitchStillStarts() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("ecdsa-secp256k1", "BROKEN");
        properties.getAlgorithmStates().put("stark-ecdsa", "BROKEN");

        // No configuration can replace what ONCHAINID verifies; refusing to start would take the switch away.
        assertThatCode(() -> check(properties, true).run(null)).doesNotThrowAnyException();
        assertThat(CryptoPolicyValidator.validate(new ConfiguredCryptoPolicy(properties), true))
                .anySatisfy(finding -> {
                    assertThat(finding.severity()).isEqualTo(CryptoPolicyValidator.Severity.WARNING);
                    assertThat(finding.toString()).contains("claim-signature").contains("break-glass");
                });
    }

    @Test
    @DisplayName("a BROKEN algorithm still in a produce suite stops start-up in production")
    void brokenProduceStopsProduction() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("aes-256-gcm", "BROKEN");

        assertThatThrownBy(() -> check(properties, true).run(null))
                .hasMessageContaining("secret-at-rest").hasMessageContaining("BROKEN");
        assertThat(List.of("secret-at-rest", "wallet-keystore")).allSatisfy(purpose ->
                assertThatThrownBy(() -> check(properties, true).run(null)).hasMessageContaining(purpose));
    }
}
