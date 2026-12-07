package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.KeyState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Cloud-KMS key readiness at start-up")
class CloudKmsReadinessCheckTest {

    private final CryptoKeyRepository repository = mock(CryptoKeyRepository.class);

    /** A KMS that knows the keys of {@code remote} by reference and fails for every other one. */
    private static CloudKmsKeySource kms(Map<String, CloudKmsKeySource.Remote> remote) {
        return new CloudKmsKeySource() {
            @Override
            String provider() {
                return "AWS_KMS";
            }

            @Override
            Remote fetch(String keyRef) {
                Remote known = remote.get(keyRef);
                if (known == null) {
                    throw new CryptoException("NotFoundException: key " + keyRef + " does not exist");
                }
                return known;
            }

            @Override
            byte[] sign(String keyRef, Remote r, byte[] message) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private CloudKmsReadinessCheck check(CloudKmsKeySource... sources) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        for (int i = 0; i < sources.length; i++) {
            factory.registerSingleton("kms" + i, sources[i]);
        }
        return new CloudKmsReadinessCheck(factory.getBeanProvider(CloudKmsKeySource.class), repository, new MockEnvironment());
    }

    private static CryptoKey key(String kid, KeyState state, AlgorithmId algorithm, String ref, byte[] spki, String provider) {
        CryptoKey key = mock(CryptoKey.class);
        when(key.getKid()).thenReturn(kid);
        when(key.getProvider()).thenReturn(provider);
        when(key.getState()).thenReturn(state);
        when(key.algorithm()).thenReturn(algorithm);
        when(key.getKeyRef()).thenReturn(ref);
        when(key.getPublicKey()).thenReturn(spki);
        return key;
    }

    @Test
    @DisplayName("no KMS source enabled: nothing is asked")
    void nothingEnabled() {
        assertThatCode(() -> check().check(true)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("ACTIVE keys must exist with the registered algorithm and public key; PENDING ones are reported only")
    void activeKeysMustMatch() throws Exception {
        byte[] mlDsa = LocalKeys.generate(AlgorithmId.ML_DSA_65).getPublic().getEncoded();
        byte[] other = LocalKeys.generate(AlgorithmId.ML_DSA_65).getPublic().getEncoded();
        CloudKmsKeySource source = kms(Map.of(
                "good", new CloudKmsKeySource.Remote(AlgorithmId.ML_DSA_65, mlDsa),
                "rotated", new CloudKmsKeySource.Remote(AlgorithmId.ML_DSA_65, other),
                "wrong-type", new CloudKmsKeySource.Remote(AlgorithmId.ML_DSA_87, mlDsa)));
        CryptoKey good = key("good", KeyState.ACTIVE, AlgorithmId.ML_DSA_65, "good", mlDsa, "AWS_KMS");
        CryptoKey pendingMissing = key("pending", KeyState.PENDING, AlgorithmId.ML_DSA_65, "gone", mlDsa, "AWS_KMS");
        CryptoKey retired = key("retired", KeyState.VERIFY_ONLY, AlgorithmId.ML_DSA_65, "gone", mlDsa, "AWS_KMS");
        CryptoKey otherProvider = key("hsm", KeyState.ACTIVE, AlgorithmId.ML_DSA_65, "pkcs11:object=x", mlDsa, "PKCS11");
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(good, pendingMissing, retired, otherProvider));

        assertThatCode(() -> check(source).check(true)).doesNotThrowAnyException();

        CryptoKey rotated = key("rotated", KeyState.ACTIVE, AlgorithmId.ML_DSA_65, "rotated", mlDsa, "AWS_KMS");
        CryptoKey wrongType = key("wrong-type", KeyState.ACTIVE, AlgorithmId.ML_DSA_65, "wrong-type", mlDsa, "AWS_KMS");
        CryptoKey missing = key("missing", KeyState.ACTIVE, AlgorithmId.ML_DSA_65, "gone", mlDsa, "AWS_KMS");
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(good, rotated, wrongType, missing));

        assertThatThrownBy(() -> check(source).check(true))
                .hasMessageContaining("rotated: AWS_KMS key rotated has another public key")
                .hasMessageContaining("wrong-type: AWS_KMS key wrong-type is a ml-dsa-87 key")
                .hasMessageContaining("missing: NotFoundException")
                .hasMessageNotContaining("good:");
        assertThatCode(() -> check(source).check(false)).as("outside production it is logged").doesNotThrowAnyException();
    }

    @Test
    @DisplayName("public keys compare by algorithm and key bits, not by the bytes of their encoding")
    void samePublicKey() throws Exception {
        byte[] ed25519 = LocalKeys.generate(AlgorithmId.ED25519).getPublic().getEncoded();
        byte[] p256 = LocalKeys.generate(AlgorithmId.ECDSA_P256).getPublic().getEncoded();

        assertThat(CloudKmsKeySource.samePublicKey(ed25519, ed25519.clone())).isTrue();
        assertThat(CloudKmsKeySource.samePublicKey(ed25519, p256)).isFalse();
    }
}
