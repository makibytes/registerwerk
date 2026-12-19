package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.GetPublicKeyRequest;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyUsageType;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SignResponse;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The AWS KMS key source against a client that signs with local keys the way AWS KMS does. */
@DisplayName("Crypto keys in AWS KMS")
class AwsKmsKeySourceTest {

    private static final String KEY = "1234abcd-12ab-34cd-56ef-1234567890ab";
    private static final Map<AlgorithmId, KeySpec> SPECS = Map.of(
            AlgorithmId.ML_DSA_44, KeySpec.ML_DSA_44, AlgorithmId.ML_DSA_65, KeySpec.ML_DSA_65,
            AlgorithmId.ML_DSA_87, KeySpec.ML_DSA_87, AlgorithmId.ED25519, KeySpec.ECC_NIST_EDWARDS25519,
            AlgorithmId.ECDSA_P256, KeySpec.ECC_NIST_P256, AlgorithmId.ECDSA_P384, KeySpec.ECC_NIST_P384);

    private final List<SignRequest> signed = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private KmsClient kms(AlgorithmId algorithm, KeyPair keys, KeySpec spec, KeyUsageType usage) {
        KmsClient client = mock(KmsClient.class);
        when(client.getPublicKey(any(Consumer.class))).thenAnswer(call -> {
            GetPublicKeyRequest request = GetPublicKeyRequest.builder().applyMutation(call.getArgument(0)).build();
            assertThat(request.keyId()).isEqualTo(KEY);
            return GetPublicKeyResponse.builder().keySpec(spec).keyUsage(usage)
                    .publicKey(SdkBytes.fromByteArray(keys.getPublic().getEncoded())).build();
        });
        when(client.sign(any(SignRequest.class))).thenAnswer(call -> {
            SignRequest request = call.getArgument(0);
            signed.add(request);
            byte[] message = request.message().asByteArray();
            byte[] signature = switch (request.messageType()) {
                case RAW -> {
                    assertThat(message.length).isLessThanOrEqualTo(4096);
                    yield LocalKeys.sign(algorithm, keys.getPrivate(), message);
                }
                case EXTERNAL_MU -> LocalKeys.signMu(keys.getPrivate(), message);
                case DIGEST -> LocalKeys.signDigest(keys.getPrivate(), message);
                default -> throw new IllegalArgumentException(request.messageTypeAsString());
            };
            return SignResponse.builder().keyId(KEY).signature(SdkBytes.fromByteArray(signature)).build();
        });
        return client;
    }

    @ParameterizedTest
    @EnumSource(value = AlgorithmId.class, names = {"ML_DSA_44", "ML_DSA_65", "ML_DSA_87", "ED25519", "ECDSA_P256", "ECDSA_P384"})
    @DisplayName("each algorithm: signed in the KMS, verified locally against the KMS's public key")
    void signsEveryAlgorithm(AlgorithmId algorithm) throws Exception {
        KeyPair keys = LocalKeys.generate(algorithm);
        AwsKmsKeySource source = new AwsKmsKeySource(() -> kms(algorithm, keys, SPECS.get(algorithm), KeyUsageType.SIGN_VERIFY));
        byte[] message = "register entry".getBytes(StandardCharsets.UTF_8);

        SigningKey key = source.open("kid", algorithm, KEY);
        byte[] signature = key.sign(message);

        SoftwareVerifyingKey verifier = new SoftwareVerifyingKey("kid", algorithm, KeyState.ACTIVE, keys.getPublic().getEncoded());
        assertThat(verifier.verify(message, signature)).isTrue();
        assertThat(source.describe(KEY).spki()).isEqualTo(keys.getPublic().getEncoded());
        SignRequest request = signed.getFirst();
        if (algorithm.id().startsWith("ecdsa")) {
            assertThat(request.messageType()).isEqualTo(MessageType.DIGEST);
        } else {
            assertThat(request.messageType()).isEqualTo(MessageType.RAW);
            assertThat(request.message().asByteArray()).isEqualTo(message);
        }
    }

    @Test
    @DisplayName("ML-DSA over more than 4096 bytes signs external μ; the signature is still the message's")
    void longMlDsaMessage() throws Exception {
        KeyPair keys = LocalKeys.generate(AlgorithmId.ML_DSA_65);
        AwsKmsKeySource source = new AwsKmsKeySource(() -> kms(AlgorithmId.ML_DSA_65, keys, KeySpec.ML_DSA_65, KeyUsageType.SIGN_VERIFY));
        byte[] message = new byte[10_000];

        byte[] signature = source.open("kid", AlgorithmId.ML_DSA_65, KEY).sign(message);

        assertThat(signed.getFirst().messageType()).isEqualTo(MessageType.EXTERNAL_MU);
        assertThat(signed.getFirst().signingAlgorithm()).isEqualTo(SigningAlgorithmSpec.ML_DSA_SHAKE_256);
        assertThat(new SoftwareVerifyingKey("kid", AlgorithmId.ML_DSA_65, KeyState.ACTIVE, keys.getPublic().getEncoded())
                .verify(message, signature)).isTrue();
    }

    @Test
    @DisplayName("Ed25519 over more than 4096 bytes is refused rather than signed as Ed25519ph")
    void longEd25519Message() throws Exception {
        KeyPair keys = LocalKeys.generate(AlgorithmId.ED25519);
        AwsKmsKeySource source = new AwsKmsKeySource(() -> kms(AlgorithmId.ED25519, keys, KeySpec.ECC_NIST_EDWARDS25519, KeyUsageType.SIGN_VERIFY));

        assertThatThrownBy(() -> source.open("kid", AlgorithmId.ED25519, KEY).sign(new byte[4097]))
                .isInstanceOf(CryptoException.class).hasMessageContaining("at most 4096 bytes");
        assertThat(signed).isEmpty();
    }

    @Test
    @DisplayName("refused: an alias, a key of another algorithm, an encryption key, a key type the module does not sign with")
    void refusals() throws Exception {
        KeyPair keys = LocalKeys.generate(AlgorithmId.ML_DSA_44);
        AwsKmsKeySource mlDsa44 = new AwsKmsKeySource(() -> kms(AlgorithmId.ML_DSA_44, keys, KeySpec.ML_DSA_44, KeyUsageType.SIGN_VERIFY));
        AwsKmsKeySource encryption = new AwsKmsKeySource(() -> kms(AlgorithmId.ML_DSA_44, keys, KeySpec.ML_DSA_44, KeyUsageType.ENCRYPT_DECRYPT));
        AwsKmsKeySource rsa = new AwsKmsKeySource(() -> kms(AlgorithmId.ML_DSA_44, keys, KeySpec.RSA_3072, KeyUsageType.SIGN_VERIFY));

        assertThatThrownBy(() -> mlDsa44.open("kid", AlgorithmId.ML_DSA_44, "alias/registerwerk-audit"))
                .isInstanceOf(CryptoException.class).hasMessageContaining("not an alias");
        assertThatThrownBy(() -> mlDsa44.open("kid", AlgorithmId.ML_DSA_65, KEY))
                .isInstanceOf(CryptoException.class).hasMessageContaining("is a ml-dsa-44 key, but key kid is registered as ml-dsa-65");
        assertThatThrownBy(() -> encryption.open("kid", AlgorithmId.ML_DSA_44, KEY))
                .isInstanceOf(CryptoException.class).hasMessageContaining("not a signing key");
        assertThatThrownBy(() -> rsa.open("kid", AlgorithmId.ML_DSA_44, KEY))
                .isInstanceOf(CryptoException.class).hasMessageContaining("RSA_3072");
        assertThat(new AwsKmsKeySource(() -> mock(KmsClient.class)).supports("AWS_KMS")).isTrue();
    }

    @Test
    @DisplayName("the KMS is asked about a key once; key ARNs and multi-region keys are accepted references")
    @SuppressWarnings("unchecked")
    void describesOnce() throws Exception {
        KeyPair keys = LocalKeys.generate(AlgorithmId.ED25519);
        KmsClient client = kms(AlgorithmId.ED25519, keys, KeySpec.ECC_NIST_EDWARDS25519, KeyUsageType.SIGN_VERIFY);
        AwsKmsKeySource source = new AwsKmsKeySource(() -> client);

        source.open("a", AlgorithmId.ED25519, KEY).sign(new byte[1]);
        source.open("a", AlgorithmId.ED25519, KEY).sign(new byte[1]);

        verify(client, times(1)).getPublicKey(any(Consumer.class));
        assertThat(AwsKmsKeySource.isKeyReference(KEY)).isTrue();
        assertThat(AwsKmsKeySource.isKeyReference("arn:aws:kms:eu-central-1:123456789012:key/" + KEY)).isTrue();
        assertThat(AwsKmsKeySource.isKeyReference("arn:aws-us-gov:kms:us-gov-west-1:123456789012:key/mrk-0123456789abcdef0123456789abcdef")).isTrue();
        assertThat(AwsKmsKeySource.isKeyReference("arn:aws:kms:eu-central-1:123456789012:alias/audit")).isFalse();
        assertThat(AwsKmsKeySource.isKeyReference(null)).isFalse();
    }
}
