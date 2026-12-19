package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.shared.ProductionMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * At start-up, for every enabled cloud-KMS key source: each ACTIVE key of its provider must name a reachable KMS key of
 * the registered algorithm whose public key is the registered one. A PENDING key that fails is reported only. In
 * production mode a failing active key refuses start-up; otherwise it is logged.
 */
@Component
class CloudKmsReadinessCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CloudKmsReadinessCheck.class);

    private final ObjectProvider<CloudKmsKeySource> sources;
    private final CryptoKeyRepository keys;
    private final ProductionMode productionMode;

    CloudKmsReadinessCheck(ObjectProvider<CloudKmsKeySource> sources, CryptoKeyRepository keys, Environment environment) {
        this.sources = sources;
        this.keys = keys;
        this.productionMode = ProductionMode.of(environment);
    }

    @Override
    public void run(ApplicationArguments args) {
        check(productionMode.enabled());
    }

    void check(boolean production) {
        List<CloudKmsKeySource> enabled = sources.orderedStream().toList();
        if (enabled.isEmpty()) {
            return;
        }
        List<String> errors = new ArrayList<>();
        for (CryptoKey key : keys.findAllByOrderByCreatedAtDesc()) {
            if (key.getState() != KeyState.ACTIVE && key.getState() != KeyState.PENDING) {
                continue;
            }
            Optional<CloudKmsKeySource> source = enabled.stream().filter(s -> s.supports(key.getProvider())).findFirst();
            if (source.isEmpty()) {
                continue;
            }
            String problem = problem(source.get(), key);
            if (problem == null) {
                continue;
            }
            if (key.getState() == KeyState.ACTIVE) {
                errors.add(problem);
            } else {
                log.warn("CRYPTO: PENDING {}", problem);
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

    private static String problem(CloudKmsKeySource source, CryptoKey key) {
        try {
            CloudKmsKeySource.Remote remote = source.describe(key.getKeyRef());
            if (remote.algorithm() != key.algorithm()) {
                return "key " + key.getKid() + ": " + key.getProvider() + " key " + key.getKeyRef() + " is a "
                        + remote.algorithm().id() + " key, registered as " + key.algorithm().id();
            }
            if (!CloudKmsKeySource.samePublicKey(remote.spki(), key.getPublicKey())) {
                return "key " + key.getKid() + ": " + key.getProvider() + " key " + key.getKeyRef()
                        + " has another public key than the registered one";
            }
            return null;
        } catch (RuntimeException e) {
            return "key " + key.getKid() + ": " + e.getMessage();
        }
    }
}
