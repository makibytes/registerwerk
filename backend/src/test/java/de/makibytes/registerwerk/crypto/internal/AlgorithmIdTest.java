package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - the algorithm registry")
class AlgorithmIdTest {

    @Test
    @DisplayName("ids, binary codes and relaxed keys are unique, so no two algorithms can be confused")
    void identifiersAreUnique() {
        Set<String> ids = new HashSet<>();
        Set<Integer> codes = new HashSet<>();
        Set<String> normalized = new HashSet<>();
        for (AlgorithmId algorithm : AlgorithmId.values()) {
            assertThat(ids.add(algorithm.id())).as(algorithm + " id").isTrue();
            assertThat(codes.add(algorithm.code())).as(algorithm + " code").isTrue();
            assertThat(normalized.add(AlgorithmId.normalize(algorithm.id()))).as(algorithm + " relaxed key").isTrue();
            assertThat(algorithm.code()).as(algorithm + " fits 16 bits").isBetween(1, 0xFFFF);
        }
        Set<String> purposes = new HashSet<>();
        for (CryptoPurpose purpose : CryptoPurpose.values()) {
            assertThat(purposes.add(AlgorithmId.normalize(purpose.id()))).as(purpose + " relaxed key").isTrue();
        }
    }

    @Test
    @DisplayName("a setting written as an environment variable finds the same algorithm")
    void relaxedLookup() {
        assertThat(AlgorithmId.byId("ML_DSA_65")).contains(AlgorithmId.ML_DSA_65);
        assertThat(AlgorithmId.byId("ml.dsa.65")).contains(AlgorithmId.ML_DSA_65);
        assertThat(AlgorithmId.byId(" ECDSA-SECP256K1 ")).contains(AlgorithmId.ECDSA_SECP256K1);
        assertThat(AlgorithmId.byId("rot13")).isEmpty();
        assertThat(AlgorithmId.byCode(0x0102)).contains(AlgorithmId.ML_DSA_65);
        assertThatThrownBy(() -> AlgorithmId.parse("nope")).hasMessageContaining("known:");
    }

    @Test
    @DisplayName("quantum-resistance is a property of the family: ECC and RSA are not, lattice and hash-based are")
    void families() {
        assertThat(AlgorithmId.ED25519.quantumResistant()).isFalse();
        assertThat(AlgorithmId.ECDSA_SECP256K1.quantumResistant()).isFalse();
        assertThat(AlgorithmId.RSA_PKCS1_SHA256.quantumResistant()).isFalse();
        assertThat(AlgorithmId.ML_DSA_65.quantumResistant()).isTrue();
        assertThat(AlgorithmId.SLH_DSA_SHA2_128S.quantumResistant()).isTrue();
        assertThat(AlgorithmId.FALCON_512.quantumResistant()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = AlgorithmId.class, names = {"ED25519", "ECDSA_P256", "ECDSA_P384", "RSA_PKCS1_SHA256",
            "ML_DSA_44", "ML_DSA_65", "ML_DSA_87", "SLH_DSA_SHA2_128S"})
    @DisplayName("every signature algorithm the software backend claims signs and verifies, and a flipped bit does not")
    void softwareSignaturesWork(AlgorithmId algorithm) throws Exception {
        TestKeys.Pair key = new TestKeys.Pair("k", algorithm);
        byte[] message = "register entry".getBytes();
        byte[] signature = key.sign(message);

        assertThat(signature.length).as("within the declared maximum").isLessThanOrEqualTo(algorithm.maxOutputBytes());
        assertThat(key.verifying().verify(message, signature)).isTrue();
        byte[] tampered = message.clone();
        tampered[0] ^= 1;
        assertThat(key.verifying().verify(tampered, signature)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = AlgorithmId.class, names = {"SLH_DSA_SHA2_192S", "SLH_DSA_SHA2_256S"})
    @DisplayName("the larger SLH-DSA parameter sets are available (signing them takes seconds, so not exercised)")
    void largerSlhDsaAvailable(AlgorithmId algorithm) throws Exception {
        assertThat(TestKeys.generate(algorithm).getPublic().getEncoded()).isNotEmpty();
    }

    @Test
    @DisplayName("digest and MAC algorithms with a JCA name exist in this JDK")
    void digestsAndMacsExist() throws Exception {
        for (AlgorithmId algorithm : AlgorithmId.values()) {
            if (algorithm.jcaName() == null) {
                continue;
            }
            if (algorithm.kind() == AlgorithmId.Kind.DIGEST) {
                assertThat(MessageDigest.getInstance(algorithm.jcaName()).getDigestLength())
                        .as(algorithm + " length").isEqualTo(algorithm.maxOutputBytes());
            } else if (algorithm.kind() == AlgorithmId.Kind.MAC) {
                assertThat(javax.crypto.Mac.getInstance(algorithm.jcaName()).getMacLength())
                        .as(algorithm + " length").isEqualTo(algorithm.maxOutputBytes());
            }
        }
        assertThat(Arrays.stream(AlgorithmId.values()).filter(a -> a.kind() == AlgorithmId.Kind.SIGNATURE).count())
                .isGreaterThan(10);
    }

    @Test
    @DisplayName("chain-dictated algorithms are named but not implemented by the software backend")
    void chainDictatedAreNotSoftware() {
        assertThat(AlgorithmId.ECDSA_SECP256K1.softwareSupported()).isFalse();
        assertThat(AlgorithmId.STARK_ECDSA.softwareSupported()).isFalse();
        assertThat(AlgorithmId.FALCON_512.softwareSupported()).isFalse();
        assertThat(AlgorithmId.KECCAK_256.softwareSupported()).isFalse();
        assertThat(AlgorithmId.ED25519.softwareSupported()).isTrue();
    }
}
