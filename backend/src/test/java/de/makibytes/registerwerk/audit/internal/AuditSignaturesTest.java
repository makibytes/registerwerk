package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SignatureService;
import de.makibytes.registerwerk.crypto.api.VerifyingKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static de.makibytes.registerwerk.audit.internal.AuditSignatures.Standing.EVIDENCE;
import static de.makibytes.registerwerk.audit.internal.AuditSignatures.Standing.INVALID;
import static de.makibytes.registerwerk.audit.internal.AuditSignatures.Standing.NOT_EVIDENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("AuditSignatures: EVIDENCE, NOT_EVIDENCE (verifies, no longer counts) or INVALID")
class AuditSignaturesTest {

    private final SignatureService signatures = mock(SignatureService.class);
    private final KeyRegistry keys = mock(KeyRegistry.class);
    private final CryptoPolicy policy = mock(CryptoPolicy.class);
    private final AuditSignatures audit = new AuditSignatures(signatures, keys, Optional.empty(), policy);
    private final byte[] data = {1, 2, 3};

    private void registered(AlgorithmId algorithm, boolean verifies) {
        VerifyingKey key = mock(VerifyingKey.class);
        when(key.state()).thenReturn(KeyState.VERIFY_ONLY);
        when(key.verify(any(), any())).thenReturn(verifies);
        when(keys.verifyingKeys(CryptoPurpose.AUDIT_ROW, algorithm)).thenReturn(List.of(key));
    }

    private void state(AlgorithmId algorithm, AlgorithmState state) {
        when(policy.state(algorithm)).thenReturn(state);
    }

    @Test
    @DisplayName("a legacy Ed25519-only signature stops counting once Ed25519 is declared BROKEN, but still verifies")
    void legacyEd25519() {
        registered(AlgorithmId.ED25519, true);
        state(AlgorithmId.ED25519, AlgorithmState.ACCEPTED);
        assertThat(audit.check(CryptoPurpose.AUDIT_ROW, false, data, new byte[64]).standing()).isEqualTo(EVIDENCE);

        state(AlgorithmId.ED25519, AlgorithmState.BROKEN);
        AuditSignatures.Check broken = audit.check(CryptoPurpose.AUDIT_ROW, false, data, new byte[64]);
        assertThat(broken.standing()).isEqualTo(NOT_EVIDENCE);
        assertThat(broken.problem()).contains("BROKEN");

        registered(AlgorithmId.ED25519, false);
        assertThat(audit.check(CryptoPurpose.AUDIT_ROW, false, data, new byte[64]).standing()).isEqualTo(INVALID);
    }

    @Test
    @DisplayName("a legacy RWH1 hybrid counts while one of its two algorithms is unbroken")
    void legacyHybrid() {
        registered(AlgorithmId.ED25519, true);
        registered(AlgorithmId.ML_DSA_65, true);
        byte[] hybrid = HybridSignature.encode(new byte[64], new byte[3309]);
        state(AlgorithmId.ED25519, AlgorithmState.BROKEN);
        state(AlgorithmId.ML_DSA_65, AlgorithmState.RECOMMENDED);
        assertThat(audit.check(CryptoPurpose.AUDIT_ROW, true, data, hybrid).standing()).isEqualTo(EVIDENCE);

        state(AlgorithmId.ML_DSA_65, AlgorithmState.BROKEN);
        assertThat(audit.check(CryptoPurpose.AUDIT_ROW, true, data, hybrid).standing()).isEqualTo(NOT_EVIDENCE);
        assertThat(audit.check(CryptoPurpose.AUDIT_ROW, true, data, new byte[10]).standing()).isEqualTo(INVALID);
    }

    @Test
    @DisplayName("RWS2: the crypto module's outcome decides; only NOT_EVIDENCE may still be carried by a renewal")
    void rws2() {
        byte[] sig = new CompositeSignature(CryptoPurpose.AUDIT_ROW, List.of(
                new CompositeSignature.Leg(AlgorithmId.ED25519, "k1", new byte[64]))).encode();
        for (var outcome : SignatureService.Outcome.values()) {
            when(signatures.verify(eq(CryptoPurpose.AUDIT_ROW), any(), any()))
                    .thenReturn(new SignatureService.VerificationResult(outcome, List.of(), ""));
            AuditSignatures.Standing expected = switch (outcome) {
                case EVIDENCE, DEGRADED_EVIDENCE -> EVIDENCE;
                case NOT_EVIDENCE -> NOT_EVIDENCE;
                case INVALID -> INVALID;
            };
            AuditSignatures.Check check = audit.check(CryptoPurpose.AUDIT_ROW, true, data, sig);
            assertThat(check.standing()).as(outcome.name()).isEqualTo(expected);
            assertThat(check.problem() == null).isEqualTo(expected == EVIDENCE);
        }
    }
}
