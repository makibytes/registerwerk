package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PKCS#11 signing-key source without a token")
class Pkcs11SigningKeySourceTest {

    private final Pkcs11SigningKeySource source = new Pkcs11SigningKeySource(new Pkcs11Token(new Pkcs11Properties()));

    @Test
    @DisplayName("switched off: it still answers for provider PKCS11, refuses to open keys and reports what it would offer")
    void disabled() {
        assertThat(source.supports("PKCS11")).isTrue();
        assertThat(source.supports("AWS_KMS")).isFalse();
        assertThatThrownBy(() -> source.open("k", AlgorithmId.ML_DSA_65, "pkcs11:object=k;type=private"))
                .isInstanceOf(Pkcs11Exception.class).hasMessageContaining("not enabled");

        var status = source.status();
        assertThat(status.enabled()).isFalse();
        assertThat(status.algorithms()).extracting(a -> a.algorithm())
                .contains("ml-dsa-65", "slh-dsa-sha2-128s", "ed25519", "ecdsa-p384");
        assertThat(status.algorithms()).allMatch(a -> !a.supported());
    }

    @Test
    @DisplayName("a malformed key reference is refused before the token is asked")
    void badReference() {
        assertThatThrownBy(() -> source.open("k", AlgorithmId.ML_DSA_65, "awskms:arn"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
