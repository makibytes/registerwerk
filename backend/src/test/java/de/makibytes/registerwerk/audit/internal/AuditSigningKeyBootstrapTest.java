package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Audit signing keys - the configured provider's keys are registered at start-up")
class AuditSigningKeyBootstrapTest {

    private static final byte[] ED = {1, 1, 1};
    private static final byte[] ML = {2, 2, 2};
    /** Every audit purpose gets both algorithms. */
    private static final int KEYS = AuditSigningKeyBootstrap.PURPOSES.size() * 2;

    private final List<CryptoKey> registry = new ArrayList<>();
    private CryptoKeyAdmin keys;
    private SigningKeyProvider provider;

    @BeforeEach
    void setUp() {
        keys = mock(CryptoKeyAdmin.class);
        when(keys.list()).thenAnswer(i -> List.copyOf(registry));
        when(keys.register(any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(i -> {
            CryptoKey key = new CryptoKey("kid-" + registry.size(), i.getArgument(1), i.getArgument(2), i.getArgument(3),
                    i.getArgument(4), i.getArgument(5), "fp", null);
            registry.add(key);
            return key;
        });
        when(keys.activate(any(), any(), any(), any())).thenAnswer(i -> {
            CryptoKey key = registry.stream().filter(k -> k.getKid().equals(i.getArgument(0))).findFirst().orElseThrow();
            key.activate(Instant.now());
            return key;
        });
        provider = mock(SigningKeyProvider.class);
        when(provider.publicKeys()).thenReturn(new SigningKeyProvider.PublicKeys(ED, ML));
        when(provider.custody()).thenReturn("ENV");
        when(provider.ed25519KeyReference()).thenReturn("env:ed25519");
        when(provider.mlDsa65KeyReference()).thenReturn("env:ml-dsa-65");
    }

    private void bootstrap() {
        new AuditSigningKeyBootstrap(Optional.of(provider), keys).afterSingletonsInstantiated();
    }

    @Test
    @DisplayName("the first key per purpose and algorithm is registered and made active, with the provider's key reference")
    void firstKeyBecomesActive() {
        bootstrap();

        assertThat(registry).hasSize(KEYS);
        assertThat(registry).allSatisfy(k -> assertThat(k.getState().name()).isEqualTo("ACTIVE"));
        assertThat(registry).extracting(CryptoKey::getKeyRef).containsOnly("env:ed25519", "env:ml-dsa-65");
        assertThat(registry).extracting(CryptoKey::getPurposeId).containsExactlyInAnyOrderElementsOf(
                AuditSigningKeyBootstrap.PURPOSES.stream().flatMap(p -> java.util.stream.Stream.of(p.id(), p.id())).toList());
        assertThat(registry).extracting(CryptoKey::getPurposeId).contains(CryptoPurpose.AUDIT_EXPORT.id());
    }

    @Test
    @DisplayName("a second start with the same keys registers nothing new")
    void restartIsIdempotent() {
        bootstrap();
        bootstrap();

        assertThat(registry).hasSize(KEYS);
        verify(keys, times(KEYS)).activate(any(), any(), eq("SYSTEM"), any());
    }

    @Test
    @DisplayName("a different key of a real provider is registered PENDING and never activated without the dual-control path")
    void changedKeyStaysPending() {
        bootstrap();
        when(provider.publicKeys()).thenReturn(new SigningKeyProvider.PublicKeys(new byte[]{9, 9}, ML));
        when(provider.ed25519KeyReference()).thenReturn("env:ed25519-new");

        bootstrap();

        List<CryptoKey> newEd = registry.stream().filter(k -> k.getKeyRef().equals("env:ed25519-new")).toList();
        assertThat(newEd).hasSize(AuditSigningKeyBootstrap.PURPOSES.size());
        assertThat(newEd).allSatisfy(k -> assertThat(k.getState().name()).isEqualTo("PENDING"));
        assertThat(registry.stream().filter(k -> k.getAlgorithmId().equals(AlgorithmId.ED25519.id())
                && k.getState().name().equals("ACTIVE"))).hasSize(AuditSigningKeyBootstrap.PURPOSES.size());
    }

    @Test
    @DisplayName("the seed-derived development provider takes over without ceremony: its keys change on every start")
    void developmentKeysAreActivatedDirectly() {
        bootstrap();
        when(provider.developmentOnly()).thenReturn(true);
        when(provider.publicKeys()).thenReturn(new SigningKeyProvider.PublicKeys(new byte[]{9, 9}, ML));

        bootstrap();

        verify(keys, times(KEYS + AuditSigningKeyBootstrap.PURPOSES.size())).activate(any(), any(), eq("SYSTEM"), any());
    }

    @Test
    @DisplayName("without a provider nothing is registered")
    void noProvider() {
        new AuditSigningKeyBootstrap(Optional.empty(), keys).afterSingletonsInstantiated();

        verify(keys, never()).register(any(), any(), any(), any(), any(), any(), any(), any());
    }
}
