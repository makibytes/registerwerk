package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmBrokenException;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrideRepository;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("The emergency switch for signatures the chain dictates")
class DefaultAlgorithmUseGateTest {

    private final AlgorithmOverrides overrides = mock(AlgorithmOverrides.class);
    private final AlgorithmOverrideRepository repository = mock(AlgorithmOverrideRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CryptoProperties properties = new CryptoProperties();

    private DefaultAlgorithmUseGate gate() {
        return new DefaultAlgorithmUseGate(new ConfiguredCryptoPolicy(properties), overrides, repository, registry);
    }

    @Test
    @DisplayName("an algorithm that is not BROKEN passes without touching the database")
    void passes() {
        assertThatCode(() -> gate().requireUsable(AlgorithmId.ECDSA_SECP256K1, "signing")).doesNotThrowAnyException();
        verifyNoInteractions(overrides);
    }

    @Test
    @DisplayName("a BROKEN algorithm is refused with the way out in the message, and the refusal is counted")
    void refuses() {
        properties.getAlgorithmStates().put("ecdsa-secp256k1", "BROKEN");
        when(overrides.openFor(AlgorithmId.ECDSA_SECP256K1)).thenReturn(Optional.empty());
        DefaultAlgorithmUseGate gate = gate();

        assertThatThrownBy(() -> gate.requireUsable(AlgorithmId.ECDSA_SECP256K1, "signing an EVM transaction"))
                .isInstanceOf(AlgorithmBrokenException.class)
                .hasMessageContaining("ecdsa-secp256k1 is declared BROKEN")
                .hasMessageContaining("signing an EVM transaction")
                .hasMessageContaining("break-glass override");
        assertThat(registry.get("registerwerk_crypto_blocked_total").tag("algorithm", "ecdsa-secp256k1")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("an open break-glass window lets it through, counted and not silent")
    void allowsUnderAWindow() {
        properties.getAlgorithmStates().put("ecdsa-secp256k1", "BROKEN");
        when(overrides.openFor(AlgorithmId.ECDSA_SECP256K1)).thenReturn(Optional.of(new AlgorithmOverride(
                AlgorithmId.ECDSA_SECP256K1, "freeze", UUID.randomUUID(), null, Instant.now().plusSeconds(60))));
        DefaultAlgorithmUseGate gate = gate();

        assertThatCode(() -> gate.requireUsable(AlgorithmId.ECDSA_SECP256K1, "freezing a token")).doesNotThrowAnyException();
        assertThat(registry.get("registerwerk_crypto_override_use_total").counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("every BROKEN algorithm shows as a gauge for the alert, and open windows are counted")
    void gauges() {
        properties.getAlgorithmStates().put("ed25519", "BROKEN");
        when(repository.countByRevokedAtIsNullAndExpiresAtAfter(any(Instant.class))).thenReturn(2L);
        gate();

        assertThat(registry.get("registerwerk_crypto_algorithm_broken").tag("algorithm", "ed25519").gauge().value())
                .isEqualTo(1.0);
        assertThat(registry.get("registerwerk_crypto_override_active").gauge().value()).isEqualTo(2.0);
        assertThat(registry.find("registerwerk_crypto_algorithm_broken").tag("algorithm", "ecdsa-secp256k1").gauge())
                .isNull();
    }
}
