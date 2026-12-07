package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.KeyState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("PKCS#11 readiness at start-up")
class Pkcs11ReadinessCheckTest {

    private final Pkcs11Token token = mock(Pkcs11Token.class);
    private final CryptoKeyRepository repository = mock(CryptoKeyRepository.class);
    private final Pkcs11ReadinessCheck check = new Pkcs11ReadinessCheck(token, repository, new MockEnvironment());

    private static CryptoKey key(String kid, KeyState state) {
        CryptoKey key = mock(CryptoKey.class);
        when(key.getKid()).thenReturn(kid);
        when(key.getProvider()).thenReturn("PKCS11");
        when(key.getState()).thenReturn(state);
        when(key.algorithm()).thenReturn(AlgorithmId.ML_DSA_65);
        when(key.getKeyRef()).thenReturn("pkcs11:object=" + kid + ";type=private");
        return key;
    }

    @Test
    @DisplayName("nothing configured and no PKCS#11 key: nothing to check")
    void nothingToCheck() {
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of());
        assertThatCode(() -> check.check(true)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an ACTIVE PKCS#11 key with PKCS#11 switched off refuses production start-up")
    void activeKeyWithoutToken() {
        CryptoKey active = key("audit-hsm", KeyState.ACTIVE);
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(active));
        when(token.enabled()).thenReturn(false);

        assertThatThrownBy(() -> check.check(true)).hasMessageContaining("audit-hsm").hasMessageContaining("enabled is false");
        assertThatCode(() -> check.check(false)).as("outside production it is logged").doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a missing mechanism or key refuses for an ACTIVE key, a PENDING one is only reported")
    void mechanismAndKey() {
        CryptoKey active = key("active-key", KeyState.ACTIVE);
        CryptoKey pending = key("pending-key", KeyState.PENDING);
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(active, pending));
        when(token.enabled()).thenReturn(true);
        when(token.info()).thenReturn(new Cryptoki.TokenInfo("t", "m", "model", "s"));
        when(token.mechanisms()).thenReturn(new Pkcs11Mechanisms(Map.of()));
        when(token.supportedMechanisms()).thenReturn(Set.of(0x1CL));

        assertThatThrownBy(() -> check.check(true)).hasMessageContaining("active-key")
                .hasMessageContaining("mechanism 0x1d").hasMessageNotContaining("pending-key");

        when(token.supportedMechanisms()).thenReturn(Set.of(0x1CL, 0x1DL));
        doThrow(new Pkcs11Exception("No private key")).when(token).requireKey(any(), any());
        assertThatThrownBy(() -> check.check(true)).hasMessageContaining("active-key: No private key");
    }

    @Test
    @DisplayName("an unreachable token refuses production start-up when a PKCS#11 key is active")
    void unreachable() {
        CryptoKey active = key("k", KeyState.ACTIVE);
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(active));
        when(token.enabled()).thenReturn(true);
        when(token.supportedMechanisms()).thenThrow(new Pkcs11Exception("C_Login", 0xA0L));

        assertThatThrownBy(() -> check.check(true)).hasMessageContaining("not usable").hasMessageContaining("CKR_PIN_INCORRECT");
    }
}
