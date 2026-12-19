package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - policy: defaults, configuration and the production floors")
class CryptoPolicyTest {

    private static CryptoProperties.Purpose purpose(String produce, Integer minPq, String... accept) {
        CryptoProperties.Purpose p = new CryptoProperties.Purpose();
        p.setProduce(produce);
        p.setMinUnbrokenPqLegs(minPq);
        p.setAccept(List.of(accept));
        return p;
    }

    @Test
    @DisplayName("without configuration every purpose has a policy that mirrors what the code did before")
    void defaults() {
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(new CryptoProperties());

        for (CryptoPurpose purpose : CryptoPurpose.values()) {
            assertThat(policy.purpose(purpose).produce()).as(purpose.id()).isNotEmpty();
            assertThat(policy.purpose(purpose).accepts(policy.purpose(purpose).produce())).isTrue();
        }
        assertThat(policy.purpose(CryptoPurpose.AUDIT_ROW).produce())
                .containsExactly(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65);
        assertThat(policy.purpose(CryptoPurpose.SESSION_TOKEN).produce()).containsExactly(AlgorithmId.HMAC_SHA512);
        assertThat(policy.purpose(CryptoPurpose.AUDIT_HASH).produce()).containsExactly(AlgorithmId.SHA_384);
        assertThat(policy.purpose(CryptoPurpose.DOCUMENT_SIGNATURE).produce()).containsExactly(AlgorithmId.ECDSA_P384);
        assertThat(policy.purpose(CryptoPurpose.DOCUMENT_SIGNATURE).accepts(List.of(AlgorithmId.RSA_PKCS1_SHA256))).isTrue();
        assertThat(policy.overriddenStates()).isEmpty();
        assertThat(CryptoPolicyValidator.validate(policy, true)).isEmpty();
    }

    @Test
    @DisplayName("every purpose's default algorithms are of the right kind (a MAC purpose never names a cipher)")
    void defaultsAreWellTyped() {
        for (CryptoPurpose purpose : CryptoPurpose.values()) {
            DefaultPolicy.of(purpose).produce().forEach(a -> assertThat(a.kind()).as(purpose.id()).isEqualTo(purpose.kind()));
        }
    }

    @Test
    @DisplayName("states and purposes are read with environment-variable spelling too")
    void relaxedKeys() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("ECDSA_SECP256K1", "broken");
        properties.getAlgorithmStates().put("ed.25519".replace(".", ""), "Deprecated");
        properties.getPurposes().put("AUDIT_ROW", purpose("ml-dsa-65", 1));

        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);

        assertThat(policy.state(AlgorithmId.ECDSA_SECP256K1)).isEqualTo(AlgorithmState.BROKEN);
        assertThat(policy.state(AlgorithmId.ED25519)).isEqualTo(AlgorithmState.DEPRECATED);
        assertThat(policy.state(AlgorithmId.ML_DSA_65)).isEqualTo(AlgorithmState.RECOMMENDED);
        assertThat(policy.overriddenStates()).containsOnlyKeys(AlgorithmId.ECDSA_SECP256K1, AlgorithmId.ED25519);
        assertThat(policy.purpose(CryptoPurpose.AUDIT_ROW).produce()).containsExactly(AlgorithmId.ML_DSA_65);
    }

    @Test
    @DisplayName("the produce suite is always accepted, and without an accept list the defaults stay accepted")
    void produceIsAccepted() {
        CryptoProperties properties = new CryptoProperties();
        properties.getPurposes().put("audit-row", purpose("ml-dsa-65+slh-dsa-sha2-128s", null));

        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);

        assertThat(policy.purpose(CryptoPurpose.AUDIT_ROW).accepts(List.of(AlgorithmId.SLH_DSA_SHA2_128S, AlgorithmId.ML_DSA_65))).isTrue();
        assertThat(policy.purpose(CryptoPurpose.AUDIT_ROW).accepts(List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65))).isTrue();
        assertThat(policy.purpose(CryptoPurpose.AUDIT_ROW).accepts(List.of(AlgorithmId.ED25519))).isFalse();
    }

    @Test
    @DisplayName("an explicit accept list retires what it leaves out")
    void explicitAcceptRetires() {
        CryptoProperties properties = new CryptoProperties();
        properties.getPurposes().put("audit-row", purpose("ml-dsa-65", 1, "ml-dsa-65"));

        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(properties);

        assertThat(policy.purpose(CryptoPurpose.AUDIT_ROW).accepts(List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65))).isFalse();
    }

    @Test
    @DisplayName("typos stop start-up and name the property and the valid values")
    void typosAreErrors() {
        CryptoProperties unknownAlgorithm = new CryptoProperties();
        unknownAlgorithm.getPurposes().put("audit-row", purpose("ed25519+ml-dsa-66", null));
        assertThatThrownBy(() -> new ConfiguredCryptoPolicy(unknownAlgorithm))
                .hasMessageContaining("registerwerk.crypto.purposes.audit-row.produce")
                .hasMessageContaining("unknown algorithm 'ml-dsa-66'").hasMessageContaining("ml-dsa-65");

        CryptoProperties unknownPurpose = new CryptoProperties();
        unknownPurpose.getPurposes().put("audit-rows", purpose("ed25519", null));
        assertThatThrownBy(() -> new ConfiguredCryptoPolicy(unknownPurpose)).hasMessageContaining("unknown purpose");

        CryptoProperties unknownState = new CryptoProperties();
        unknownState.getAlgorithmStates().put("ed25519", "SHAKY");
        assertThatThrownBy(() -> new ConfiguredCryptoPolicy(unknownState)).hasMessageContaining("is not one of");

        CryptoProperties wrongKind = new CryptoProperties();
        wrongKind.getPurposes().put("session-token", purpose("ml-dsa-65", null));
        assertThatThrownBy(() -> new ConfiguredCryptoPolicy(wrongKind))
                .hasMessageContaining("session-token needs MAC algorithms");

        CryptoProperties suiteOfMacs = new CryptoProperties();
        suiteOfMacs.getPurposes().put("session-token", purpose("hmac-sha512+hmac-sha256", null));
        assertThatThrownBy(() -> new ConfiguredCryptoPolicy(suiteOfMacs)).hasMessageContaining("exactly one");
    }

    @Test
    @DisplayName("production mode refuses long-lived evidence without a quantum-resistant leg")
    void productionFloor() {
        CryptoProperties classicalOnly = new CryptoProperties();
        classicalOnly.getPurposes().put("audit-row", purpose("ed25519", 0));
        ConfiguredCryptoPolicy policy = new ConfiguredCryptoPolicy(classicalOnly);

        assertThat(CryptoPolicyValidator.validate(policy, true))
                .filteredOn(f -> f.severity() == CryptoPolicyValidator.Severity.ERROR)
                .extracting(CryptoPolicyValidator.Finding::toString)
                .anySatisfy(m -> assertThat(m).contains("audit-row").contains("quantum-resistant"))
                .anySatisfy(m -> assertThat(m).contains("min-unbroken-pq-legs"));
        assertThat(CryptoPolicyValidator.validate(policy, false)).isEmpty();
    }

    @Test
    @DisplayName("producing with a BROKEN algorithm is an error in every mode; DEPRECATED only warns")
    void brokenProduceIsAlwaysAnError() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("hmac-sha512", "BROKEN");
        properties.getAlgorithmStates().put("hmac-sha1", "DEPRECATED");   // the TOTP default, declared by the operator

        List<CryptoPolicyValidator.Finding> findings =
                CryptoPolicyValidator.validate(new ConfiguredCryptoPolicy(properties), false);

        assertThat(findings).anyMatch(f -> f.severity() == CryptoPolicyValidator.Severity.ERROR
                && f.toString().contains("session-token") && f.toString().contains("BROKEN"));
        assertThat(findings).anyMatch(f -> f.severity() == CryptoPolicyValidator.Severity.WARNING
                && f.toString().contains("totp") && f.toString().contains("DEPRECATED"));
    }

    @Test
    @DisplayName("min-unbroken-pq-legs above what the produce suite can supply is an error")
    void unsatisfiablePolicy() {
        CryptoProperties properties = new CryptoProperties();
        properties.getAlgorithmStates().put("ml-dsa-65", "BROKEN");

        assertThat(CryptoPolicyValidator.validate(new ConfiguredCryptoPolicy(properties), false))
                .anyMatch(f -> f.severity() == CryptoPolicyValidator.Severity.ERROR
                        && f.toString().contains("could count as evidence"));
    }
}
