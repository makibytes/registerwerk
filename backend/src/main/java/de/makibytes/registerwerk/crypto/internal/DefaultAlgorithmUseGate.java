package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmBrokenException;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrideRepository;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * {@link AlgorithmUseGate} on the policy and the open break-glass windows. The common case, an algorithm that is not
 * BROKEN, costs one map lookup and no database access. The metrics are what an alert watches: a gauge per BROKEN
 * algorithm, the number of open windows, and counters for refusals and for uses under a window.
 */
@Component
class DefaultAlgorithmUseGate implements AlgorithmUseGate {

    private static final Logger log = LoggerFactory.getLogger(DefaultAlgorithmUseGate.class);

    private final CryptoPolicy policy;
    private final AlgorithmOverrides overrides;
    private final MeterRegistry registry;

    DefaultAlgorithmUseGate(CryptoPolicy policy, AlgorithmOverrides overrides, AlgorithmOverrideRepository repository,
                            MeterRegistry registry) {
        this.policy = policy;
        this.overrides = overrides;
        this.registry = registry;
        policy.overriddenStates().forEach((algorithm, state) -> {
            if (state == AlgorithmState.BROKEN) {
                Gauge.builder("registerwerk_crypto_algorithm_broken", () -> 1)
                        .description("1 for every algorithm the operator declared BROKEN")
                        .tag("algorithm", algorithm.id()).register(registry);
            }
        });
        Gauge.builder("registerwerk_crypto_override_active",
                        () -> repository.countByRevokedAtIsNullAndExpiresAtAfter(Instant.now()))
                .description("Open break-glass windows for algorithms declared BROKEN")
                .register(registry);
    }

    @Override
    public void requireUsable(AlgorithmId algorithm, String use) {
        if (policy.state(algorithm) != AlgorithmState.BROKEN) {
            return;
        }
        if (overrides.openFor(algorithm).isPresent()) {
            Counter.builder("registerwerk_crypto_override_use_total")
                    .description("Signatures made with a BROKEN algorithm under a break-glass window")
                    .tag("algorithm", algorithm.id()).register(registry).increment();
            log.warn("{} is BROKEN; {} proceeds under a break-glass override", algorithm.id(), use);
            return;
        }
        Counter.builder("registerwerk_crypto_blocked_total")
                .description("Signatures refused because the algorithm is declared BROKEN")
                .tag("algorithm", algorithm.id()).register(registry).increment();
        throw new AlgorithmBrokenException(algorithm, use);
    }
}
