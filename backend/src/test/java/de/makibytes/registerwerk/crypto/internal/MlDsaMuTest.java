package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.KeyState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ML-DSA external μ (FIPS 204)")
class MlDsaMuTest {

    @ParameterizedTest
    @EnumSource(value = AlgorithmId.class, names = {"ML_DSA_44", "ML_DSA_65", "ML_DSA_87"})
    @DisplayName("μ from the public key equals Bouncy Castle's, and a signature made from it is the message's ML-DSA signature")
    void muSignsTheMessage(AlgorithmId algorithm) throws Exception {
        KeyPair keys = LocalKeys.generate(algorithm);
        byte[] message = "a long export manifest".repeat(400).getBytes(StandardCharsets.UTF_8);

        byte[] mu = MlDsaMu.of(algorithm, keys.getPublic().getEncoded(), message);
        byte[] signature = LocalKeys.signMu(keys.getPrivate(), mu);

        assertThat(mu).hasSize(64).isEqualTo(LocalKeys.calculateMu(keys.getPrivate(), message));
        SoftwareVerifyingKey verifier = new SoftwareVerifyingKey("k", algorithm, KeyState.ACTIVE, keys.getPublic().getEncoded());
        assertThat(verifier.verify(message, signature)).isTrue();
        assertThat(verifier.verify("another".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
    }

    @Test
    @DisplayName("a public key of another parameter set or algorithm is refused")
    void wrongKey() throws Exception {
        byte[] mlDsa44 = LocalKeys.generate(AlgorithmId.ML_DSA_44).getPublic().getEncoded();

        assertThatThrownBy(() -> MlDsaMu.of(AlgorithmId.ML_DSA_65, mlDsa44, new byte[1]))
                .isInstanceOf(CryptoException.class).hasMessageContaining("1312 bytes, not 1952");
        assertThatThrownBy(() -> MlDsaMu.of(AlgorithmId.ED25519, mlDsa44, new byte[1]))
                .isInstanceOf(CryptoException.class).hasMessageContaining("not ML-DSA");
    }
}
