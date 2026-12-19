package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SignatureService.LegStatus;
import de.makibytes.registerwerk.crypto.api.SignatureService.Outcome;
import de.makibytes.registerwerk.crypto.api.SignatureService.VerificationResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - composite signatures: AND semantics and the evidence rules")
class DefaultSignatureServiceTest {

    private static final byte[] DATA = "audit row 42".getBytes();

    private TestKeys.InMemoryRegistry registry;

    @BeforeEach
    void keys() throws Exception {
        registry = new TestKeys.InMemoryRegistry()
                .add(new TestKeys.Pair("ed-1", AlgorithmId.ED25519))
                .add(new TestKeys.Pair("mldsa-1", AlgorithmId.ML_DSA_65));
    }

    private DefaultSignatureService service(CryptoProperties properties) {
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);
        return new DefaultSignatureService(policy, registry, new CryptoMetrics(new SimpleMeterRegistry(), policy));
    }

    private static CryptoProperties with(String state, String algorithm) {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put(algorithm, state);
        return properties;
    }

    @Test
    @DisplayName("a hybrid signature verifies, and nothing else changes that")
    void hybridVerifies() {
        DefaultSignatureService service = service(new CryptoProperties());
        byte[] signature = service.sign(CryptoPurpose.AUDIT_ROW, DATA);

        VerificationResult result = service.verify(CryptoPurpose.AUDIT_ROW, DATA, signature);

        assertThat(result.outcome()).isEqualTo(Outcome.EVIDENCE);
        assertThat(result.legs()).extracting(l -> l.status()).containsOnly(LegStatus.VALID);
        assertThat(CompositeSignature.decode(signature).algorithms())
                .containsExactly(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65);
    }

    @Test
    @DisplayName("changed data, a swapped leg or a flipped signature bit makes it invalid (AND, not OR)")
    void anyBadLegIsInvalid() {
        DefaultSignatureService service = service(new CryptoProperties());
        byte[] signature = service.sign(CryptoPurpose.AUDIT_ROW, DATA);

        assertThat(service.verify(CryptoPurpose.AUDIT_ROW, "audit row 43".getBytes(), signature).outcome())
                .isEqualTo(Outcome.INVALID);

        CompositeSignature parsed = CompositeSignature.decode(signature);
        byte[] flipped = parsed.legs().get(1).signature();
        flipped[10] ^= 1;
        CompositeSignature forged = new CompositeSignature(CryptoPurpose.AUDIT_ROW, List.of(
                parsed.legs().get(0), new CompositeSignature.Leg(AlgorithmId.ML_DSA_65, "mldsa-1", flipped)));
        VerificationResult result = service.verify(CryptoPurpose.AUDIT_ROW, DATA, forged.encode());
        assertThat(result.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(result.legs()).extracting(l -> l.status())
                .containsExactly(LegStatus.VALID, LegStatus.BAD_SIGNATURE);
    }

    @Test
    @DisplayName("a leg cut out of a composite does not pass as a standalone signature")
    void strippedLegIsRefused() {
        DefaultSignatureService service = service(new CryptoProperties());
        CompositeSignature parsed = CompositeSignature.decode(service.sign(CryptoPurpose.AUDIT_ROW, DATA));
        CompositeSignature onlyEd = new CompositeSignature(CryptoPurpose.AUDIT_ROW, List.of(parsed.legs().get(0)));

        VerificationResult result = service.verify(CryptoPurpose.AUDIT_ROW, DATA, onlyEd.encode());

        assertThat(result.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(result.reason()).contains("not accepted");

        // Even where a classical-only suite is accepted, the stripped leg signed a message naming both algorithms.
        CryptoProperties lenient = new CryptoProperties();
        CryptoProperties.Purpose purpose = new CryptoProperties.Purpose();
        purpose.setAccept(List.of("ed25519+ml-dsa-65", "ed25519"));
        lenient.getPurposes().put("audit-row", purpose);
        VerificationResult stillInvalid = service(lenient).verify(CryptoPurpose.AUDIT_ROW, DATA, onlyEd.encode());
        assertThat(stillInvalid.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(stillInvalid.legs().get(0).status()).isEqualTo(LegStatus.BAD_SIGNATURE);
    }

    @Test
    @DisplayName("a signature made for one purpose is not accepted for another")
    void purposeIsBound() {
        DefaultSignatureService service = service(new CryptoProperties());
        byte[] signature = service.sign(CryptoPurpose.AUDIT_ROW, DATA);

        VerificationResult result = service.verify(CryptoPurpose.AUDIT_EXPORT, DATA, signature);

        assertThat(result.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(result.reason()).contains("signed for audit-row");
    }

    @Test
    @DisplayName("Ed25519 declared BROKEN: the hybrid still counts as evidence through ML-DSA, marked degraded")
    void classicalLegBrokenStillEvidence() {
        byte[] signature = service(new CryptoProperties()).sign(CryptoPurpose.AUDIT_ROW, DATA);

        VerificationResult result = service(with("BROKEN", "ed25519")).verify(CryptoPurpose.AUDIT_ROW, DATA, signature);

        assertThat(result.outcome()).isEqualTo(Outcome.DEGRADED_EVIDENCE);
        assertThat(result.isEvidence()).isTrue();
        assertThat(result.legs()).extracting(l -> l.status())
                .containsExactly(LegStatus.VALID_BROKEN_ALGORITHM, LegStatus.VALID);
    }

    @Test
    @DisplayName("both legs broken, or the quantum-resistant one: cryptographically valid but not evidence")
    void noUnbrokenQuantumLegIsNotEvidence() {
        byte[] signature = service(new CryptoProperties()).sign(CryptoPurpose.AUDIT_ROW, DATA);

        CryptoProperties pqBroken = with("BROKEN", "ml-dsa-65");
        VerificationResult result = service(pqBroken).verify(CryptoPurpose.AUDIT_ROW, DATA, signature);

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVIDENCE);
        assertThat(result.isEvidence()).isFalse();
        assertThat(result.reason()).contains("quantum-resistant");
    }

    @Test
    @DisplayName("a compromised key's signature verifies but never counts; the other leg carries the trust")
    void compromisedKeyDoesNotCount() {
        DefaultSignatureService service = service(new CryptoProperties());
        byte[] signature = service.sign(CryptoPurpose.AUDIT_ROW, DATA);
        registry.get("ed-1").state = KeyState.COMPROMISED;

        VerificationResult result = service.verify(CryptoPurpose.AUDIT_ROW, DATA, signature);

        assertThat(result.outcome()).isEqualTo(Outcome.DEGRADED_EVIDENCE);
        assertThat(result.legs().get(0).status()).isEqualTo(LegStatus.VALID_COMPROMISED_KEY);

        registry.get("mldsa-1").state = KeyState.COMPROMISED;
        assertThat(service.verify(CryptoPurpose.AUDIT_ROW, DATA, signature).outcome()).isEqualTo(Outcome.NOT_EVIDENCE);
    }

    @Test
    @DisplayName("a retired key still verifies what it signed; a pending key does not")
    void verifyOnlyAndPending() {
        DefaultSignatureService service = service(new CryptoProperties());
        byte[] signature = service.sign(CryptoPurpose.AUDIT_ROW, DATA);

        registry.get("ed-1").state = KeyState.VERIFY_ONLY;
        assertThat(service.verify(CryptoPurpose.AUDIT_ROW, DATA, signature).outcome()).isEqualTo(Outcome.EVIDENCE);

        registry.get("ed-1").state = KeyState.PENDING;
        VerificationResult pending = service.verify(CryptoPurpose.AUDIT_ROW, DATA, signature);
        assertThat(pending.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(pending.legs().get(0).status()).isEqualTo(LegStatus.UNKNOWN_KEY);
    }

    @Test
    @DisplayName("moving the policy forward keeps yesterday's signatures verifying")
    void policyChangeKeepsOldSignatures() throws Exception {
        byte[] oldSignature = service(new CryptoProperties()).sign(CryptoPurpose.AUDIT_ROW, DATA);

        registry.add(new TestKeys.Pair("slh-1", AlgorithmId.SLH_DSA_SHA2_128S));
        CryptoProperties moved = new CryptoProperties();
        CryptoProperties.Purpose purpose = new CryptoProperties.Purpose();
        purpose.setProduce("ml-dsa-65+slh-dsa-sha2-128s");
        moved.getPurposes().put("audit-row", purpose);
        DefaultSignatureService service = service(moved);

        byte[] newSignature = service.sign(CryptoPurpose.AUDIT_ROW, DATA);
        assertThat(CompositeSignature.decode(newSignature).algorithms())
                .containsExactly(AlgorithmId.ML_DSA_65, AlgorithmId.SLH_DSA_SHA2_128S);
        assertThat(service.verify(CryptoPurpose.AUDIT_ROW, DATA, newSignature).outcome()).isEqualTo(Outcome.EVIDENCE);
        assertThat(service.verify(CryptoPurpose.AUDIT_ROW, DATA, oldSignature).outcome()).isEqualTo(Outcome.EVIDENCE);
    }

    @Test
    @DisplayName("signing never uses a BROKEN algorithm, and a missing key says which one")
    void signingRefusals() {
        assertThatThrownBy(() -> service(with("BROKEN", "ed25519")).sign(CryptoPurpose.AUDIT_ROW, DATA))
                .isInstanceOf(CryptoException.class).hasMessageContaining("ed25519 is declared BROKEN");

        TestKeys.InMemoryRegistry empty = new TestKeys.InMemoryRegistry();
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(new CryptoProperties());
        DefaultSignatureService noKeys = new DefaultSignatureService(policy, empty,
                new CryptoMetrics(new SimpleMeterRegistry(), policy));
        assertThatThrownBy(() -> noKeys.sign(CryptoPurpose.AUDIT_ROW, DATA))
                .hasMessageContaining("no active ed25519 key");
    }

    @Test
    @DisplayName("garbage is INVALID with a reason, not an exception")
    void garbageIsInvalid() {
        VerificationResult result = service(new CryptoProperties())
                .verify(CryptoPurpose.AUDIT_ROW, DATA, "not a signature".getBytes());
        assertThat(result.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(result.reason()).contains("not an RWS2");
    }
}
