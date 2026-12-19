package de.makibytes.registerwerk.crypto.internal;

import com.google.cloud.kms.v1.AsymmetricSignRequest;
import com.google.cloud.kms.v1.AsymmetricSignResponse;
import com.google.cloud.kms.v1.ChecksummedData;
import com.google.cloud.kms.v1.CryptoKeyVersion;
import com.google.cloud.kms.v1.CryptoKeyVersion.CryptoKeyVersionAlgorithm;
import com.google.cloud.kms.v1.CryptoKeyVersion.CryptoKeyVersionState;
import com.google.cloud.kms.v1.GetPublicKeyRequest;
import com.google.cloud.kms.v1.KeyManagementServiceClient;
import com.google.cloud.kms.v1.PublicKey;
import com.google.protobuf.ByteString;
import com.google.protobuf.Int64Value;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.KeyState;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The GCP KMS key source against a client that signs with local keys the way Cloud KMS does. */
@DisplayName("Crypto keys in Google Cloud KMS")
class GcpKmsKeySourceTest {

    private static final String VERSION = "projects/p/locations/europe-west3/keyRings/r/cryptoKeys/audit/cryptoKeyVersions/1";
    private static final Map<AlgorithmId, CryptoKeyVersionAlgorithm> ALGORITHMS = Map.of(
            AlgorithmId.ML_DSA_44, CryptoKeyVersionAlgorithm.PQ_SIGN_ML_DSA_44,
            AlgorithmId.ML_DSA_65, CryptoKeyVersionAlgorithm.PQ_SIGN_ML_DSA_65,
            AlgorithmId.ML_DSA_87, CryptoKeyVersionAlgorithm.PQ_SIGN_ML_DSA_87,
            AlgorithmId.SLH_DSA_SHA2_128S, CryptoKeyVersionAlgorithm.PQ_SIGN_SLH_DSA_SHA2_128S,
            AlgorithmId.ED25519, CryptoKeyVersionAlgorithm.EC_SIGN_ED25519,
            AlgorithmId.ECDSA_P256, CryptoKeyVersionAlgorithm.EC_SIGN_P256_SHA256,
            AlgorithmId.ECDSA_P384, CryptoKeyVersionAlgorithm.EC_SIGN_P384_SHA384);

    private final List<AsymmetricSignRequest> signed = new ArrayList<>();

    private KeyManagementServiceClient kms(AlgorithmId algorithm, KeyPair keys, CryptoKeyVersionAlgorithm kmsAlgorithm,
                                           CryptoKeyVersionState state, UnaryOperator<AsymmetricSignResponse> tamper) {
        KeyManagementServiceClient client = mock(KeyManagementServiceClient.class);
        when(client.getCryptoKeyVersion(anyString())).thenReturn(CryptoKeyVersion.newBuilder().setName(VERSION)
                .setAlgorithm(kmsAlgorithm).setState(state).build());
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(keys.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n";
        when(client.getPublicKey(anyString())).thenReturn(PublicKey.newBuilder().setPem(pem)
                .setPemCrc32C(Int64Value.of(GcpKmsKeySource.crc32c(pem.getBytes(StandardCharsets.UTF_8)))).build());
        when(client.getPublicKey(any(GetPublicKeyRequest.class))).thenAnswer(call -> {
            GetPublicKeyRequest request = call.getArgument(0);
            assertThat(request.getPublicKeyFormat()).isEqualTo(PublicKey.PublicKeyFormat.NIST_PQC);
            byte[] raw = SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()).getPublicKeyData().getOctets();
            return PublicKey.newBuilder().setPublicKey(ChecksummedData.newBuilder().setData(ByteString.copyFrom(raw))
                    .setCrc32CChecksum(Int64Value.of(GcpKmsKeySource.crc32c(raw)))).build();
        });
        when(client.asymmetricSign(any(AsymmetricSignRequest.class))).thenAnswer(call -> {
            AsymmetricSignRequest request = call.getArgument(0);
            signed.add(request);
            byte[] signature;
            AsymmetricSignResponse.Builder response = AsymmetricSignResponse.newBuilder().setName(request.getName());
            if (request.hasDigest()) {
                byte[] digest = (algorithm == AlgorithmId.ECDSA_P256 ? request.getDigest().getSha256()
                        : request.getDigest().getSha384()).toByteArray();
                assertThat(GcpKmsKeySource.crc32c(digest)).isEqualTo(request.getDigestCrc32C().getValue());
                signature = LocalKeys.signDigest(keys.getPrivate(), digest);
                response.setVerifiedDigestCrc32C(true);
            } else {
                byte[] data = request.getData().toByteArray();
                assertThat(GcpKmsKeySource.crc32c(data)).isEqualTo(request.getDataCrc32C().getValue());
                signature = LocalKeys.sign(algorithm, keys.getPrivate(), data);
                response.setVerifiedDataCrc32C(true);
            }
            response.setSignature(ByteString.copyFrom(signature))
                    .setSignatureCrc32C(Int64Value.of(GcpKmsKeySource.crc32c(signature)));
            return tamper.apply(response.build());
        });
        return client;
    }

    private GcpKmsKeySource source(AlgorithmId algorithm, KeyPair keys) {
        return new GcpKmsKeySource(() -> kms(algorithm, keys, ALGORITHMS.get(algorithm), CryptoKeyVersionState.ENABLED,
                UnaryOperator.identity()));
    }

    @ParameterizedTest
    @EnumSource(value = AlgorithmId.class,
            names = {"ML_DSA_44", "ML_DSA_65", "ML_DSA_87", "SLH_DSA_SHA2_128S", "ED25519", "ECDSA_P256", "ECDSA_P384"})
    @DisplayName("each algorithm: public key as the registry stores it, signature made in the KMS verifies locally")
    void signsEveryAlgorithm(AlgorithmId algorithm) throws Exception {
        KeyPair keys = LocalKeys.generate(algorithm);
        GcpKmsKeySource source = source(algorithm, keys);
        byte[] message = "register entry".getBytes(StandardCharsets.UTF_8);

        byte[] signature = source.open("kid", algorithm, VERSION).sign(message);

        byte[] spki = source.describe(VERSION).spki();
        assertThat(SubjectPublicKeyInfo.getInstance(spki).getAlgorithm().getAlgorithm())
                .isEqualTo(SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()).getAlgorithm().getAlgorithm());
        assertThat(new SoftwareVerifyingKey("kid", algorithm, KeyState.ACTIVE, spki).verify(message, signature)).isTrue();
        assertThat(signed.getFirst().hasDigest()).isEqualTo(algorithm.id().startsWith("ecdsa"));
    }

    @Test
    @DisplayName("refused: a disabled version, a pre-hash or external-μ key, a key of another algorithm, a reference that is not a version")
    void refusals() throws Exception {
        KeyPair keys = LocalKeys.generate(AlgorithmId.ML_DSA_65);
        GcpKmsKeySource disabled = new GcpKmsKeySource(() -> kms(AlgorithmId.ML_DSA_65, keys,
                CryptoKeyVersionAlgorithm.PQ_SIGN_ML_DSA_65, CryptoKeyVersionState.DISABLED, UnaryOperator.identity()));
        GcpKmsKeySource externalMu = new GcpKmsKeySource(() -> kms(AlgorithmId.ML_DSA_65, keys,
                CryptoKeyVersionAlgorithm.PQ_SIGN_ML_DSA_65_EXTERNAL_MU, CryptoKeyVersionState.ENABLED, UnaryOperator.identity()));
        GcpKmsKeySource mlDsa65 = source(AlgorithmId.ML_DSA_65, keys);

        assertThatThrownBy(() -> disabled.open("kid", AlgorithmId.ML_DSA_65, VERSION))
                .isInstanceOf(CryptoException.class).hasMessageContaining("DISABLED");
        assertThatThrownBy(() -> externalMu.open("kid", AlgorithmId.ML_DSA_65, VERSION))
                .isInstanceOf(CryptoException.class).hasMessageContaining("PQ_SIGN_ML_DSA_65_EXTERNAL_MU");
        assertThatThrownBy(() -> mlDsa65.open("kid", AlgorithmId.ML_DSA_87, VERSION))
                .isInstanceOf(CryptoException.class).hasMessageContaining("registered as ml-dsa-87");
        assertThatThrownBy(() -> mlDsa65.open("kid", AlgorithmId.ML_DSA_65, "projects/p/locations/l/keyRings/r/cryptoKeys/k"))
                .isInstanceOf(CryptoException.class).hasMessageContaining("key version");
    }

    @Test
    @DisplayName("a damaged signature, an unconfirmed message checksum or an answer for another key is refused")
    void integrity() throws Exception {
        KeyPair keys = LocalKeys.generate(AlgorithmId.ED25519);
        List<UnaryOperator<AsymmetricSignResponse>> tampering = List.of(
                r -> r.toBuilder().setSignatureCrc32C(Int64Value.of(r.getSignatureCrc32C().getValue() + 1)).build(),
                r -> r.toBuilder().setVerifiedDataCrc32C(false).build(),
                r -> r.toBuilder().setName(VERSION.replace("Versions/1", "Versions/2")).build());
        List<String> messages = List.of("CRC32C mismatch", "did not confirm the checksum", "answered for");
        for (int i = 0; i < tampering.size(); i++) {
            UnaryOperator<AsymmetricSignResponse> tamper = tampering.get(i);
            GcpKmsKeySource source = new GcpKmsKeySource(() -> kms(AlgorithmId.ED25519, keys,
                    CryptoKeyVersionAlgorithm.EC_SIGN_ED25519, CryptoKeyVersionState.ENABLED, tamper));
            assertThatThrownBy(() -> source.open("kid", AlgorithmId.ED25519, VERSION).sign(new byte[3]))
                    .isInstanceOf(CryptoException.class).hasMessageContaining(messages.get(i));
        }
    }
}
