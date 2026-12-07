package de.makibytes.registerwerk.crypto.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import de.makibytes.registerwerk.crypto.api.VerifyingKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The registry the signature service uses: public keys and states from {@code crypto_key}, private keys through the
 * {@link SigningKeySource} that matches each key's provider.
 *
 * <p>Lookups are cached for {@link #TTL}; changes made through {@link CryptoKeyService} evict immediately on this node,
 * so on another node a key marked compromised can sign for up to the TTL longer. Verification keys are held locally, so a
 * KMS or HSM outage never stops anyone from checking evidence.
 */
@Component
class DatabaseKeyRegistry implements KeyRegistry {

    static final Duration TTL = Duration.ofSeconds(30);
    private static final Logger log = LoggerFactory.getLogger(DatabaseKeyRegistry.class);

    private final CryptoKeyRepository repository;
    private final List<SigningKeySource> sources;
    private final Cache<String, Optional<VerifyingKey>> verifying = Caffeine.newBuilder()
            .expireAfterWrite(TTL).maximumSize(2_000).build();
    private final Cache<String, List<VerifyingKey>> all = Caffeine.newBuilder()
            .expireAfterWrite(TTL).maximumSize(200).build();
    private final Cache<String, Optional<SigningKey>> signing = Caffeine.newBuilder()
            .expireAfterWrite(TTL).maximumSize(200).build();

    DatabaseKeyRegistry(CryptoKeyRepository repository, List<SigningKeySource> sources) {
        this.repository = repository;
        this.sources = sources;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SigningKey> activeSigningKey(CryptoPurpose purpose, AlgorithmId algorithm) {
        return signing.get(purpose.id() + "/" + algorithm.id(), ignored ->
                repository.findByPurposeAndAlgorithmAndState(purpose.id(), algorithm.id(), KeyState.ACTIVE)
                        .map(this::open));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<VerifyingKey> verifyingKey(CryptoPurpose purpose, String kid) {
        return verifying.get(purpose.id() + "/" + kid, ignored ->
                repository.findByKid(kid)
                        .filter(key -> key.getPurposeId().equals(purpose.id()))
                        .flatMap(this::verifier));
    }

    @Override
    @Transactional(readOnly = true)
    public List<VerifyingKey> verifyingKeys(CryptoPurpose purpose, AlgorithmId algorithm) {
        return all.get(purpose.id() + "/" + algorithm.id(), ignored ->
                repository.findAllByPurposeAndAlgorithmOrderByCreatedAtDesc(purpose.id(), algorithm.id()).stream()
                        .filter(key -> key.getState().canVerify())
                        .flatMap(key -> verifier(key).stream())
                        .toList());
    }

    SigningKey open(CryptoKey key) {
        SigningKeySource source = sources.stream().filter(s -> s.supports(key.getProvider())).findFirst()
                .orElseThrow(() -> new IllegalStateException("No key source for provider " + key.getProvider()
                        + " (key " + key.getKid() + ")"));
        return source.open(key.getKid(), key.algorithm(), key.getKeyRef());
    }

    /**
     * The public key the custody itself reports for a reference, where it can (a cloud KMS); empty where it cannot (a
     * PKCS#11 token is asked through key generation instead). Refuses a reference that names a key of another algorithm.
     */
    Optional<byte[]> custodyPublicKey(String provider, AlgorithmId algorithm, String keyRef) {
        Optional<SigningKeySource> source = sources.stream().filter(s -> s.supports(provider)).findFirst();
        if (source.isEmpty() || !(source.get() instanceof CloudKmsKeySource kms)) {
            return Optional.empty();
        }
        CloudKmsKeySource.Remote remote = kms.describe(keyRef);
        if (remote.algorithm() != algorithm) {
            throw new IllegalArgumentException(provider + " key " + keyRef + " is a " + remote.algorithm().id()
                    + " key, not " + algorithm.id());
        }
        return Optional.of(remote.spki());
    }

    boolean hasSource(String provider) {
        return sources.stream().anyMatch(s -> s.supports(provider));
    }

    private Optional<VerifyingKey> verifier(CryptoKey key) {
        try {
            return Optional.of(new SoftwareVerifyingKey(key.getKid(), key.algorithm(), key.getState(), key.getPublicKey()));
        } catch (GeneralSecurityException | RuntimeException e) {
            log.error("CRYPTO: the public key of {} cannot be loaded: {}", key.getKid(), e.getMessage());
            return Optional.empty();
        }
    }

    void evictAll() {
        verifying.invalidateAll();
        signing.invalidateAll();
        all.invalidateAll();
    }
}
