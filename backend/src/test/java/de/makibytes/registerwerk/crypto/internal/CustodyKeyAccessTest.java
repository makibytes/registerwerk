package de.makibytes.registerwerk.crypto.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CustodyKeys;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("CustodyKeys - existing keys of a configured custody, opened without registering them")
class CustodyKeyAccessTest {

    private final DatabaseKeyRegistry registry = mock(DatabaseKeyRegistry.class);
    private final SigningKeySource gcp = mock(SigningKeySource.class);
    private final CustodyKeyAccess access = new CustodyKeyAccess(registry, List.of(gcp));

    @Test
    @DisplayName("a key reference names its KMS: a Cloud KMS key version is GCP, anything else AWS")
    void kmsProviderFromTheReference() {
        assertThat(CustodyKeys.kmsProviderOf("projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1"))
                .isEqualTo(CustodyKeys.GCP_KMS);
        assertThat(CustodyKeys.kmsProviderOf("arn:aws:kms:eu-central-1:111122223333:key/1234"))
                .isEqualTo(CustodyKeys.AWS_KMS);
        assertThat(CustodyKeys.kmsProviderOf("alias/registerwerk")).isEqualTo(CustodyKeys.AWS_KMS);
        assertThat(CustodyKeys.kmsProviderOf(null)).isEqualTo(CustodyKeys.AWS_KMS);
    }

    @Test
    @DisplayName("a custody is available when the registry has a source for it")
    void availability() {
        when(registry.hasSource("GCP_KMS")).thenReturn(true);

        assertThat(access.available("GCP_KMS")).isTrue();
        assertThat(access.available("AWS_KMS")).isFalse();
    }

    @Test
    @DisplayName("the key is opened through the source of its provider, with the reference as its id")
    void opensThroughTheMatchingSource() {
        SigningKey key = mock(SigningKey.class);
        when(gcp.supports("GCP_KMS")).thenReturn(true);
        when(gcp.open("ref", AlgorithmId.ED25519, "ref")).thenReturn(key);

        assertThat(access.open("GCP_KMS", AlgorithmId.ED25519, "ref")).isSameAs(key);
        assertThatThrownBy(() -> access.open("AWS_KMS", AlgorithmId.ED25519, "ref"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("No AWS_KMS custody is configured");
    }

    @Test
    @DisplayName("a public key the custody cannot read is reported as unreadable, not as an internal error")
    void publicKeyFailuresAreExplained() {
        when(registry.custodyPublicKey("GCP_KMS", AlgorithmId.ED25519, "ok")).thenReturn(Optional.of(new byte[] {1}));
        when(registry.custodyPublicKey("GCP_KMS", AlgorithmId.ED25519, "down")).thenThrow(new IllegalStateException("deadline"));
        when(registry.custodyPublicKey("GCP_KMS", AlgorithmId.ED25519, "wrong"))
                .thenThrow(new IllegalArgumentException("is a ml-dsa-65 key, not ed25519"));

        assertThat(access.publicKey("GCP_KMS", AlgorithmId.ED25519, "ok")).contains(new byte[] {1});
        assertThatThrownBy(() -> access.publicKey("GCP_KMS", AlgorithmId.ED25519, "down"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cannot be read: deadline");
        assertThatThrownBy(() -> access.publicKey("GCP_KMS", AlgorithmId.ED25519, "wrong"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not ed25519");
    }
}
