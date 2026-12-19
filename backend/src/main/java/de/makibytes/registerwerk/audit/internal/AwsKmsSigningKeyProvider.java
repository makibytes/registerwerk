package de.makibytes.registerwerk.audit.internal;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

import java.time.Instant;

/**
 * Hybrid audit signing with two AWS KMS keys of key usage {@code SIGN_VERIFY}: an
 * {@code ECC_NIST_EDWARDS25519} key (signed with {@code ED25519_SHA_512}) and an {@code ML_DSA_65} key
 * (signed with {@code ML_DSA_SHAKE_256}), both over the raw message.
 *
 * <p>Activate with {@code registerwerk.audit.signing.provider=AWS_KMS},
 * {@code registerwerk.audit.signing.aws-kms.ed25519-key-id} and {@code …aws-kms.ml-dsa-key-id} (key id
 * or ARN). Region and credentials come from the SDK's default chain.
 */
@Component
@ConditionalOnProperty(name = "registerwerk.audit.signing.provider", havingValue = "AWS_KMS")
class AwsKmsSigningKeyProvider extends HybridSigningKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(AwsKmsSigningKeyProvider.class);

    private final KmsClient client;
    private final String ed25519KeyId;
    private final String mlDsaKeyId;
    private final Instant createdAt;

    @org.springframework.beans.factory.annotation.Autowired
    AwsKmsSigningKeyProvider(
            @Value("${registerwerk.audit.signing.aws-kms.ed25519-key-id:}") String ed25519KeyId,
            @Value("${registerwerk.audit.signing.aws-kms.ml-dsa-key-id:}") String mlDsaKeyId) {
        this(ed25519KeyId, mlDsaKeyId, KmsClient::create);
    }

    AwsKmsSigningKeyProvider(String ed25519KeyId, String mlDsaKeyId,
                             java.util.function.Supplier<KmsClient> clientFactory) {
        require(ed25519KeyId, "registerwerk.audit.signing.aws-kms.ed25519-key-id");
        require(mlDsaKeyId, "registerwerk.audit.signing.aws-kms.ml-dsa-key-id");
        this.ed25519KeyId = ed25519KeyId;
        this.mlDsaKeyId = mlDsaKeyId;
        this.client = clientFactory.get();
        usePublicKeys(publicKey(ed25519KeyId, KeySpec.ECC_NIST_EDWARDS25519),
                publicKey(mlDsaKeyId, KeySpec.ML_DSA_65));
        Instant first = created(ed25519KeyId);
        Instant second = created(mlDsaKeyId);
        this.createdAt = first.isBefore(second) ? first : second;
        log.info("Audit signing with AWS KMS keys {} and {}", ed25519KeyId, mlDsaKeyId);
    }

    private static void require(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property + " is required when registerwerk.audit.signing.provider=AWS_KMS");
        }
    }

    /** The key's SubjectPublicKeyInfo, refusing a key of another type. */
    private byte[] publicKey(String keyId, KeySpec expected) {
        var response = client.getPublicKey(request -> request.keyId(keyId));
        if (response.keySpec() != expected) {
            throw new IllegalStateException("AWS KMS key " + keyId + " is a " + response.keySpecAsString()
                    + " key; expected " + expected);
        }
        return response.publicKey().asByteArray();
    }

    private Instant created(String keyId) {
        return client.describeKey(request -> request.keyId(keyId)).keyMetadata().creationDate();
    }

    @PreDestroy
    void close() {
        client.close();
    }

    @Override
    public String name() {
        return "AWS_KMS_ED25519_ML_DSA_65";
    }

    @Override
    public String custody() { return "AWS_KMS"; }

    @Override
    public String ed25519KeyReference() { return ed25519KeyId; }

    @Override
    public String mlDsa65KeyReference() { return mlDsaKeyId; }

    @Override
    protected byte[] signEd25519(byte[] data) {
        return signRaw(ed25519KeyId, SigningAlgorithmSpec.ED25519_SHA_512, data);
    }

    @Override
    protected byte[] signMlDsa65(byte[] data) {
        return signRaw(mlDsaKeyId, SigningAlgorithmSpec.ML_DSA_SHAKE_256, data);
    }

    private byte[] signRaw(String keyId, SigningAlgorithmSpec algorithm, byte[] data) {
        return client.sign(request -> request.keyId(keyId)
                        .messageType(MessageType.RAW)
                        .signingAlgorithm(algorithm)
                        .message(SdkBytes.fromByteArray(data)))
                .signature().asByteArray();
    }

    @Override
    public Instant createdAt() {
        return createdAt;
    }
}
