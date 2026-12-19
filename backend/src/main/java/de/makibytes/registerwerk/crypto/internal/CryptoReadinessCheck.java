package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.shared.ProductionMode;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Refuses to start (in production mode) on a crypto policy that would sign long-lived evidence with only
 * quantum-vulnerable algorithms, or produce anything with an algorithm declared {@code BROKEN}. Outside production
 * the same findings are logged.
 */
@Component
class CryptoReadinessCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CryptoReadinessCheck.class);

    private final CryptoPolicy policy;
    private final ProductionMode productionMode;

    CryptoReadinessCheck(CryptoPolicy policy, Environment environment, MeterRegistry registry) {
        this.policy = policy;
        this.productionMode = ProductionMode.of(environment);
        for (AlgorithmState state : new AlgorithmState[]{AlgorithmState.DEPRECATED, AlgorithmState.BROKEN}) {
            Gauge.builder("registerwerk_crypto_algorithms", policy, p -> count(p, state))
                    .description("Algorithms currently declared in this state")
                    .tag("state", state.name()).register(registry);
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        check(productionMode.enabled());
    }

    void check(boolean production) {
        List<CryptoPolicyValidator.Finding> findings = CryptoPolicyValidator.validate(policy, production);
        policy.overriddenStates().forEach((algorithm, state) ->
                log.warn("CRYPTO: {} is declared {} (default {})", algorithm, state, algorithm.defaultState()));
        findings.stream().filter(f -> f.severity() == CryptoPolicyValidator.Severity.WARNING)
                .forEach(f -> log.warn("CRYPTO: {}", f));
        List<CryptoPolicyValidator.Finding> errors = findings.stream()
                .filter(f -> f.severity() == CryptoPolicyValidator.Severity.ERROR).toList();
        if (errors.isEmpty()) {
            return;
        }
        String message = "CRYPTO: " + errors.stream().map(CryptoPolicyValidator.Finding::toString)
                .collect(Collectors.joining("; "));
        if (production) {
            throw new IllegalStateException(message);
        }
        log.warn("{} (refused in production mode)", message);
    }

    private static double count(CryptoPolicy policy, AlgorithmState state) {
        return java.util.Arrays.stream(AlgorithmId.values()).filter(a -> policy.state(a) == state).count();
    }
}
