package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.KeyUsageType;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Signing keys in AWS KMS (provider {@code AWS_KMS}): ML-DSA-44/65/87, Ed25519, ECDSA P-256 and P-384. The reference
 * is the key id or key ARN; an alias is refused, because it can be pointed at another key later. Region and
 * credentials come from the SDK's default chain. Activate with {@code registerwerk.crypto.kms.aws.enabled=true}.
 *
 * <p>AWS KMS signs at most 4096 bytes of a raw message. A longer message is signed as ML-DSA "external μ" (the same
 * signature, computed from a 64-byte representative); a longer Ed25519 message is refused, since the alternative AWS
 * offers (Ed25519ph) is a different signature. ECDSA signs a digest made here, so it has no limit.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "registerwerk.crypto.kms.aws.enabled", havingValue = "true")
class AwsKmsKeySource extends CloudKmsKeySource {

    static final String PROVIDER = "AWS_KMS";
    static final int RAW_MESSAGE_LIMIT = 4096;
    private static final Pattern KEY = Pattern.compile("(arn:aws[a-z-]*:kms:[a-z0-9-]+:[0-9]{12}:key/)?"
            + "(mrk-[0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})");

    private final KmsClient client;

    @Autowired
    AwsKmsKeySource() {
        this(KmsClient::create);
    }

    AwsKmsKeySource(Supplier<KmsClient> clientFactory) {
        this.client = clientFactory.get();
    }

    @PreDestroy
    void close() {
        client.close();
    }

    @Override
    String provider() {
        return PROVIDER;
    }

    @Override
    Remote fetch(String keyRef) {
        if (!isKeyReference(keyRef)) {
            throw new CryptoException("An AWS KMS key reference is a key id or key ARN (not an alias, which can be "
                    + "re-pointed): '" + keyRef + "'");
        }
        GetPublicKeyResponse response = client.getPublicKey(request -> request.keyId(keyRef));
        if (response.keyUsage() != KeyUsageType.SIGN_VERIFY) {
            throw new CryptoException("AWS KMS key " + keyRef + " is not a signing key (" + response.keyUsageAsString() + ")");
        }
        AlgorithmId algorithm = switch (response.keySpec()) {
            case ML_DSA_44 -> AlgorithmId.ML_DSA_44;
            case ML_DSA_65 -> AlgorithmId.ML_DSA_65;
            case ML_DSA_87 -> AlgorithmId.ML_DSA_87;
            case ECC_NIST_EDWARDS25519 -> AlgorithmId.ED25519;
            case ECC_NIST_P256 -> AlgorithmId.ECDSA_P256;
            case ECC_NIST_P384 -> AlgorithmId.ECDSA_P384;
            case null, default -> throw new CryptoException("AWS KMS key " + keyRef + " is a "
                    + response.keySpecAsString() + " key, which the crypto module does not sign with");
        };
        return new Remote(algorithm, response.publicKey().asByteArray());
    }

    @Override
    byte[] sign(String keyRef, Remote remote, byte[] message) {
        SignRequest.Builder request = SignRequest.builder().keyId(keyRef);
        switch (remote.algorithm()) {
            case ML_DSA_44, ML_DSA_65, ML_DSA_87 -> {
                request.signingAlgorithm(SigningAlgorithmSpec.ML_DSA_SHAKE_256);
                if (message.length <= RAW_MESSAGE_LIMIT) {
                    request.messageType(MessageType.RAW).message(SdkBytes.fromByteArray(message));
                } else {
                    request.messageType(MessageType.EXTERNAL_MU)
                            .message(SdkBytes.fromByteArray(MlDsaMu.of(remote.algorithm(), remote.spki(), message)));
                }
            }
            case ED25519 -> {
                if (message.length > RAW_MESSAGE_LIMIT) {
                    throw new CryptoException("AWS KMS signs at most " + RAW_MESSAGE_LIMIT + " bytes with Ed25519; this "
                            + "message has " + message.length);
                }
                request.signingAlgorithm(SigningAlgorithmSpec.ED25519_SHA_512).messageType(MessageType.RAW)
                        .message(SdkBytes.fromByteArray(message));
            }
            case ECDSA_P256 -> request.signingAlgorithm(SigningAlgorithmSpec.ECDSA_SHA_256).messageType(MessageType.DIGEST)
                    .message(SdkBytes.fromByteArray(digest("SHA-256", message)));
            case ECDSA_P384 -> request.signingAlgorithm(SigningAlgorithmSpec.ECDSA_SHA_384).messageType(MessageType.DIGEST)
                    .message(SdkBytes.fromByteArray(digest("SHA-384", message)));
            default -> throw new CryptoException("AWS KMS does not sign " + remote.algorithm().id() + " here");
        }
        return client.sign(request.build()).signature().asByteArray();
    }

    static boolean isKeyReference(String keyRef) {
        return keyRef != null && KEY.matcher(keyRef).matches();
    }

    static byte[] digest(String algorithm, byte[] message) {
        try {
            return MessageDigest.getInstance(algorithm).digest(message);
        } catch (NoSuchAlgorithmException e) {
            throw new CryptoException(algorithm + " is not available", e);
        }
    }
}
