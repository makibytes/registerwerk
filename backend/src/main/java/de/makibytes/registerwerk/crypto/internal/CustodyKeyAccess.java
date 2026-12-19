package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CustodyKeys;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
class CustodyKeyAccess implements CustodyKeys {

    private final DatabaseKeyRegistry registry;
    private final List<SigningKeySource> sources;

    CustodyKeyAccess(DatabaseKeyRegistry registry, List<SigningKeySource> sources) {
        this.registry = registry;
        this.sources = sources;
    }

    @Override
    public boolean available(String provider) {
        return registry.hasSource(provider);
    }

    @Override
    public Optional<byte[]> publicKey(String provider, AlgorithmId algorithm, String keyRef) {
        try {
            return registry.custodyPublicKey(provider, algorithm, keyRef);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("The public key of " + provider + " key " + keyRef
                    + " cannot be read: " + e.getMessage(), e);
        }
    }

    @Override
    public SigningKey open(String provider, AlgorithmId algorithm, String keyRef) {
        SigningKeySource source = sources.stream().filter(s -> s.supports(provider)).findFirst()
                .orElseThrow(() -> new IllegalStateException("No " + provider + " custody is configured for "
                        + "this instance"));
        return source.open(keyRef, algorithm, keyRef);
    }
}
