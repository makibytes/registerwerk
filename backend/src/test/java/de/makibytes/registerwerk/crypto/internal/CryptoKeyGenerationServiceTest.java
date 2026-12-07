package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Key generation in a custody, then registration")
class CryptoKeyGenerationServiceTest {

    /** Records what it was asked to make and to remove. */
    static final class FakeCustody implements KeyCustody {
        final List<String> generated = new ArrayList<>();
        final List<String> discarded = new ArrayList<>();

        @Override public String provider() { return "PKCS11"; }

        @Override public Generated generate(String label, AlgorithmId algorithm) {
            generated.add(label);
            return new Generated("pkcs11:object=" + label + ";type=private", new byte[]{1});
        }

        @Override public void discard(String keyRef) { discarded.add(keyRef); }

        @Override public CryptoKeyGeneration.CustodyStatus status() {
            return new CryptoKeyGeneration.CustodyStatus("PKCS11", false, null, null, null, List.of(), null);
        }
    }

    private final FakeCustody custody = new FakeCustody();
    private final CryptoKeyAdmin admin = mock(CryptoKeyAdmin.class);
    private final CryptoKeyRepository repository = mock(CryptoKeyRepository.class);
    private final CryptoKeyGenerationService service = new CryptoKeyGenerationService(List.of(custody), admin, repository);
    private final UUID actor = UUID.randomUUID();

    @Test
    @DisplayName("the key is made in the custody under its id and registered with the custody's reference")
    void generatesAndRegisters() {
        CryptoKey registered = mock(CryptoKey.class);
        when(repository.findByKid("audit-hsm-1")).thenReturn(Optional.empty());
        when(admin.register(eq("audit-hsm-1"), eq(CryptoPurpose.AUDIT_ROW), eq(AlgorithmId.ML_DSA_65), eq("PKCS11"),
                eq("pkcs11:object=audit-hsm-1;type=private"), any(), eq(actor), eq("REGISTRY_ADMIN"))).thenReturn(registered);

        assertThat(service.generate("audit-hsm-1", CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "pkcs11", actor,
                "REGISTRY_ADMIN")).isSameAs(registered);
        assertThat(custody.generated).containsExactly("audit-hsm-1");
        assertThat(service.providers()).containsExactly("PKCS11");
    }

    @Test
    @DisplayName("a blank key id is derived; the derived id is what the token object is labelled")
    void derivedKid() {
        when(repository.findByKid(anyString())).thenReturn(Optional.empty());
        service.generate(" ", CryptoPurpose.AUDIT_EXPORT, AlgorithmId.SLH_DSA_SHA2_128S, "PKCS11", actor, "REGISTRY_ADMIN");

        assertThat(custody.generated).singleElement().asString().matches("audit-export-slh-dsa-sha2-128s-[0-9a-f]{12}");
    }

    @Test
    @DisplayName("when registration fails after generation, the new objects are removed and the error is kept")
    void discardsOnRegistrationFailure() {
        when(repository.findByKid("k1")).thenReturn(Optional.empty());
        when(admin.register(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("bad public key"));

        assertThatThrownBy(() -> service.generate("k1", CryptoPurpose.AUDIT_ROW, AlgorithmId.ED25519, "PKCS11", actor,
                "REGISTRY_ADMIN")).hasMessage("bad public key");
        assertThat(custody.discarded).containsExactly("pkcs11:object=k1;type=private");
    }

    @Test
    @DisplayName("what registration would refuse is refused before anything is made")
    void refusesFirst() {
        when(repository.findByKid("taken")).thenReturn(Optional.of(mock(CryptoKey.class)));

        assertThatThrownBy(() -> service.generate("taken", CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "PKCS11",
                actor, "REGISTRY_ADMIN")).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> service.generate("k", CryptoPurpose.AUDIT_ROW, AlgorithmId.FALCON_512, "PKCS11", actor,
                "REGISTRY_ADMIN")).hasMessageContaining("software verifier");
        assertThatThrownBy(() -> service.generate("k", CryptoPurpose.WEBHOOK_MAC, AlgorithmId.ML_DSA_65, "PKCS11", actor,
                "REGISTRY_ADMIN")).hasMessageContaining("not a signature purpose");
        assertThatThrownBy(() -> service.generate("bad kid!", CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "PKCS11",
                actor, "REGISTRY_ADMIN")).hasMessageContaining("key id");
        assertThatThrownBy(() -> service.generate("k", CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "AWS_KMS", actor,
                "REGISTRY_ADMIN")).hasMessageContaining("No custody");
        assertThat(custody.generated).isEmpty();
        verify(admin, org.mockito.Mockito.never()).register(any(), any(), any(), any(), any(), any(), any(), any());
    }
}
