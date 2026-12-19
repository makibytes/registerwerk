package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** What the application does with which algorithm, so an operator sees a deprecated one still in use before it matters. */
@Component
public class CryptoMetrics {

    private final MeterRegistry registry;
    private final CryptoPolicy policy;

    CryptoMetrics(MeterRegistry registry, CryptoPolicy policy) {
        this.registry = registry;
        this.policy = policy;
    }

    public void used(CryptoPurpose purpose, AlgorithmId algorithm, String operation) {
        Counter.builder("registerwerk_crypto_operations_total")
                .description("Cryptographic operations by purpose, algorithm and operation")
                .tag("purpose", purpose.id()).tag("algorithm", algorithm.id()).tag("operation", operation)
                .register(registry).increment();
        AlgorithmState state = policy.state(algorithm);
        if (state == AlgorithmState.DEPRECATED || state == AlgorithmState.BROKEN) {
            Counter.builder("registerwerk_crypto_deprecated_use_total")
                    .description("Operations that used an algorithm declared DEPRECATED or BROKEN")
                    .tag("purpose", purpose.id()).tag("algorithm", algorithm.id()).tag("state", state.name())
                    .register(registry).increment();
        }
    }
}
