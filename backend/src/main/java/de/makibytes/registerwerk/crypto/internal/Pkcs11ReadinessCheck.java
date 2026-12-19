package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.shared.ProductionMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * At start-up: every ACTIVE key of provider {@code PKCS11} must be usable, which means the token is enabled and
 * reachable, implements the key's sign mechanism, and holds exactly one private key of the right type under the key's
 * reference. A PENDING key that is not usable is reported but refuses nothing. In production mode an unusable active
 * key refuses start-up; otherwise it is logged.
 */
@Component
class Pkcs11ReadinessCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(Pkcs11ReadinessCheck.class);

    private final Pkcs11Token token;
    private final CryptoKeyRepository keys;
    private final ProductionMode productionMode;

    Pkcs11ReadinessCheck(Pkcs11Token token, CryptoKeyRepository keys, Environment environment) {
        this.token = token;
        this.keys = keys;
        this.productionMode = ProductionMode.of(environment);
    }

    @Override
    public void run(ApplicationArguments args) {
        check(productionMode.enabled());
    }

    void check(boolean production) {
        List<CryptoKey> pkcs11 = keys.findAllByOrderByCreatedAtDesc().stream()
                .filter(k -> Pkcs11SigningKeySource.PROVIDER.equals(k.getProvider()))
                .filter(k -> k.getState() == KeyState.ACTIVE || k.getState() == KeyState.PENDING)
                .toList();
        if (!token.enabled() && pkcs11.isEmpty()) {
            return;
        }
        List<String> errors = new ArrayList<>();
        if (!token.enabled()) {
            pkcs11.stream().filter(k -> k.getState() == KeyState.ACTIVE).forEach(k -> errors.add("key " + k.getKid()
                    + " is ACTIVE in PKCS#11 but registerwerk.crypto.pkcs11.enabled is false"));
        } else {
            try {
                Set<Long> mechanisms = token.supportedMechanisms();
                Cryptoki.TokenInfo info = token.info();
                log.info("CRYPTO: PKCS#11 token '{}' ({} {}): {} mechanisms", info.label(), info.manufacturer(),
                        info.model(), mechanisms.size());
                for (CryptoKey key : pkcs11) {
                    String problem = problem(key, mechanisms);
                    if (problem == null) {
                        continue;
                    }
                    if (key.getState() == KeyState.ACTIVE) {
                        errors.add(problem);
                    } else {
                        log.warn("CRYPTO: PENDING {}", problem);
                    }
                }
            } catch (RuntimeException e) {
                errors.add("the PKCS#11 token is not usable: " + e.getMessage());
            }
        }
        if (errors.isEmpty()) {
            return;
        }
        String message = "CRYPTO: " + String.join("; ", errors);
        if (production) {
            throw new IllegalStateException(message);
        }
        log.warn("{} (refused in production mode)", message);
    }

    private String problem(CryptoKey key, Set<Long> mechanisms) {
        var mechanism = token.mechanisms().of(key.algorithm());
        if (mechanism.isEmpty()) {
            return "key " + key.getKid() + ": the PKCS#11 backend does not sign with " + key.algorithm();
        }
        if (!mechanisms.contains(mechanism.get().sign())) {
            return "key " + key.getKid() + ": the token does not offer mechanism 0x"
                    + Long.toHexString(mechanism.get().sign()) + " for " + key.algorithm()
                    + " (set registerwerk.crypto.pkcs11.mechanisms." + key.algorithm().id() + ".sign for a vendor number)";
        }
        try {
            token.requireKey(Pkcs11Uri.parse(key.getKeyRef()), key.algorithm());
            return null;
        } catch (RuntimeException e) {
            return "key " + key.getKid() + ": " + e.getMessage();
        }
    }
}
