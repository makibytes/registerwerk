package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("DatabaseKeyRegistry cache: a lookup racing a key change never keeps the old key cached")
class DatabaseKeyRegistryCacheTest {

    private static CryptoKey key(String kid) {
        CryptoKey key = mock(CryptoKey.class);
        when(key.getKid()).thenReturn(kid);
        when(key.getProvider()).thenReturn("TEST");
        when(key.algorithm()).thenReturn(AlgorithmId.ML_DSA_65);
        when(key.getKeyRef()).thenReturn("ref/" + kid);
        return key;
    }

    private static SigningKeySource source() {
        return new SigningKeySource() {
            @Override
            public boolean supports(String provider) {
                return "TEST".equals(provider);
            }

            @Override
            public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
                return new SigningKey() {
                    @Override public String kid() { return kid; }
                    @Override public AlgorithmId algorithm() { return algorithm; }
                    @Override public byte[] sign(byte[] message) { return new byte[0]; }
                };
            }
        };
    }

    @Test
    @DisplayName("a load that read the old active key before an eviction is returned once, but not cached")
    void loadAcrossEvictionIsNotCached() throws Exception {
        CryptoKeyRepository repository = mock(CryptoKeyRepository.class);
        DatabaseKeyRegistry registry = new DatabaseKeyRegistry(repository, List.of(source()));
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch evicted = new CountDownLatch(1);
        AtomicReference<CryptoKey> active = new AtomicReference<>(key("old"));
        when(repository.findByPurposeAndAlgorithmAndState(anyString(), anyString(), any(KeyState.class))).thenAnswer(inv -> {
            CryptoKey seen = active.get();
            if (seen.getKid().equals("old")) {
                reading.countDown();
                assertThat(evicted.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return Optional.of(seen);
        });

        CompletableFuture<Optional<SigningKey>> racing = CompletableFuture.supplyAsync(
                () -> registry.activeSigningKey(CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65));
        assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();
        active.set(key("new"));          // the key change commits ...
        registry.evictAll();             // ... and evicts while the racing load still holds the old state
        evicted.countDown();

        assertThat(racing.get(5, TimeUnit.SECONDS)).map(SigningKey::kid).contains("old");
        assertThat(registry.activeSigningKey(CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65)).map(SigningKey::kid)
                .contains("new");
        assertThat(registry.activeSigningKey(CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65)).map(SigningKey::kid)
                .as("the fresh value is cached").contains("new");
        verify(repository, times(2)).findByPurposeAndAlgorithmAndState(anyString(), anyString(), any(KeyState.class));
    }
}
