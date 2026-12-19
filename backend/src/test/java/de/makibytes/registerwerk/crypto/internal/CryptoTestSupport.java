package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.MacService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** Builds crypto-module services from properties for tests in other packages, without a Spring context. */
public final class CryptoTestSupport {

    private CryptoTestSupport() {
    }

    public static MacService macs(CryptoProperties properties) {
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);
        return new JcaMacService(policy, new CryptoMetrics(new SimpleMeterRegistry(), policy));
    }
}
