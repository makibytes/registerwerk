package de.makibytes.registerwerk.audit.internal;

import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.DescribeKeyRequest;
import software.amazon.awssdk.services.kms.model.DescribeKeyResponse;
import software.amazon.awssdk.services.kms.model.GetPublicKeyRequest;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.KeyMetadata;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SignResponse;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The cloud providers without a cloud: the AWS one against a KMS client that signs with local keys, the GCP
 * one as far as it goes without credentials (its configuration guards and key decoding).
 */
@DisplayName("Audit signing — AWS KMS and GCP KMS providers")
class CloudKmsSigningKeyProviderTest {

    private static final byte[] DATA = "entry hash".getBytes(StandardCharsets.UTF_8);

    private static KeyPair keys(String algorithm) throws Exception {
        return KeyPairGenerator.getInstance(algorithm).generateKeyPair();
    }

    @SuppressWarnings("unchecked")
    private static KmsClient kms(Map<String, KeyPair> keys, Map<String, KeySpec> specs, List<SignRequest> signed) {
        KmsClient client = mock(KmsClient.class);
        when(client.getPublicKey(any(Consumer.class))).thenAnswer(call -> {
            var request = GetPublicKeyRequest.builder().applyMutation(call.getArgument(0)).build();
            return GetPublicKeyResponse.builder().keySpec(specs.get(request.keyId()))
                    .publicKey(SdkBytes.fromByteArray(keys.get(request.keyId()).getPublic().getEncoded())).build();
        });
        when(client.describeKey(any(Consumer.class))).thenAnswer(call -> {
            var request = DescribeKeyRequest.builder().applyMutation(call.getArgument(0)).build();
            Instant created = request.keyId().equals("ed") ? Instant.parse("2026-02-01T00:00:00Z")
                    : Instant.parse("2026-01-01T00:00:00Z");
            return DescribeKeyResponse.builder()
                    .keyMetadata(KeyMetadata.builder().keyId(request.keyId()).creationDate(created).build()).build();
        });
        when(client.sign(any(Consumer.class))).thenAnswer(call -> {
            SignRequest request = SignRequest.builder().applyMutation(call.getArgument(0)).build();
            signed.add(request);
            Signature signature = Signature.getInstance(request.keyId().equals("ed") ? "Ed25519" : "ML-DSA-65");
            signature.initSign(keys.get(request.keyId()).getPrivate());
            signature.update(request.message().asByteArray());
            return SignResponse.builder().signature(SdkBytes.fromByteArray(signature.sign())).build();
        });
        return client;
    }

    @Test
    void awsSignsBothHalvesOverTheRawMessage() throws Exception {
        List<SignRequest> signed = new ArrayList<>();
        KmsClient client = kms(Map.of("ed", keys("Ed25519"), "pq", keys("ML-DSA-65")),
                Map.of("ed", KeySpec.ECC_NIST_EDWARDS25519, "pq", KeySpec.ML_DSA_65), signed);
        var provider = new AwsKmsSigningKeyProvider("ed", "pq", () -> client);

        byte[] signature = provider.sign(DATA);

        assertThat(provider.verify(DATA, signature)).isTrue();
        assertThat(signed).extracting(SignRequest::signingAlgorithm)
                .containsExactly(SigningAlgorithmSpec.ED25519_SHA_512, SigningAlgorithmSpec.ML_DSA_SHAKE_256);
        assertThat(signed).extracting(SignRequest::messageType).containsOnly(MessageType.RAW);
        assertThat(provider.createdAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    void awsRefusesAKeyOfAnotherType() throws Exception {
        KmsClient client = kms(Map.of("ed", keys("Ed25519"), "pq", keys("ML-DSA-65")),
                Map.of("ed", KeySpec.ECC_NIST_EDWARDS25519, "pq", KeySpec.ML_DSA_44), new ArrayList<>());

        assertThatThrownBy(() -> new AwsKmsSigningKeyProvider("ed", "pq", () -> client))
                .hasMessageContaining("ML_DSA_44").hasMessageContaining("expected ML_DSA_65");
    }

    @Test
    void bothProvidersNameTheMissingSetting() {
        assertThatThrownBy(() -> new AwsKmsSigningKeyProvider("ed", " ", () -> mock(KmsClient.class)))
                .hasMessageContaining("registerwerk.audit.signing.aws-kms.ml-dsa-key-id");
        assertThatThrownBy(() -> new GcpKmsSigningKeyProvider("", "pq"))
                .hasMessageContaining("registerwerk.audit.signing.gcp-kms.key-version");
        assertThatThrownBy(() -> new GcpKmsSigningKeyProvider("ed", null))
                .hasMessageContaining("registerwerk.audit.signing.gcp-kms.ml-dsa-key-version");
    }

    @Test
    void gcpDecodesTheEd25519PemAndWrapsTheRawMlDsaKey() throws Exception {
        byte[] ed25519 = keys("Ed25519").getPublic().getEncoded();
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(ed25519) + "\n-----END PUBLIC KEY-----\n";
        byte[] mlDsa = keys("ML-DSA-65").getPublic().getEncoded();
        byte[] raw = SubjectPublicKeyInfo.getInstance(mlDsa).getPublicKeyData().getBytes();

        assertThat(GcpKmsSigningKeyProvider.decodeSubjectPublicKeyInfoPem(pem)).isEqualTo(ed25519);
        assertThat(raw).hasSize(1952);
        assertThat(GcpKmsSigningKeyProvider.mlDsa65SubjectPublicKeyInfo(raw)).isEqualTo(mlDsa);
    }
}
