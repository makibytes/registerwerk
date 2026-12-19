package de.makibytes.registerwerk.crypto.internal;

import com.google.cloud.kms.v1.AsymmetricSignRequest;
import com.google.cloud.kms.v1.AsymmetricSignResponse;
import com.google.cloud.kms.v1.CryptoKeyVersion;
import com.google.cloud.kms.v1.Digest;
import com.google.cloud.kms.v1.GetPublicKeyRequest;
import com.google.cloud.kms.v1.KeyManagementServiceClient;
import com.google.cloud.kms.v1.PublicKey;
import com.google.protobuf.ByteString;
import com.google.protobuf.Int64Value;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import jakarta.annotation.PreDestroy;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;

/**
 * Signing keys in Google Cloud KMS (provider {@code GCP_KMS}): ML-DSA-44/65/87, SLH-DSA-SHA2-128s, Ed25519, ECDSA P-256
 * and P-384. The reference is a key <em>version</em>
 * ({@code projects/P/locations/L/keyRings/R/cryptoKeys/K/cryptoKeyVersions/V}); credentials come from Application
 * Default Credentials or GKE Workload Identity. Activate with {@code registerwerk.crypto.kms.gcp.enabled=true}.
 *
 * <p>Pure ML-DSA, SLH-DSA and Ed25519 sign the message itself; ECDSA signs a digest made here. Every request and
 * response carries a CRC32C checksum, as Google recommends, so a message or signature damaged on the way is refused.
 * The pre-hash and external-μ key versions ({@code PQ_SIGN_HASH_SLH_DSA_…}, {@code …_EXTERNAL_MU}) are not used: their
 * signatures are not those of the pure algorithms the registry verifies.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "registerwerk.crypto.kms.gcp.enabled", havingValue = "true")
class GcpKmsKeySource extends CloudKmsKeySource {

    static final String PROVIDER = "GCP_KMS";
    private static final Pattern VERSION = Pattern.compile(
            "projects/[^/]+/locations/[^/]+/keyRings/[^/]+/cryptoKeys/[^/]+/cryptoKeyVersions/[0-9]+");

    private final KeyManagementServiceClient client;

    @Autowired
    GcpKmsKeySource() {
        this(() -> {
            try {
                return KeyManagementServiceClient.create();
            } catch (IOException e) {
                throw new UncheckedIOException("GCP KMS client creation failed", e);
            }
        });
    }

    GcpKmsKeySource(Supplier<KeyManagementServiceClient> clientFactory) {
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
        if (keyRef == null || !VERSION.matcher(keyRef).matches()) {
            throw new CryptoException("A GCP KMS key reference is a key version, projects/…/cryptoKeys/…/"
                    + "cryptoKeyVersions/N: '" + keyRef + "'");
        }
        CryptoKeyVersion version = client.getCryptoKeyVersion(keyRef);
        if (version.getState() != CryptoKeyVersion.CryptoKeyVersionState.ENABLED) {
            throw new CryptoException("GCP KMS key version " + keyRef + " is " + version.getState());
        }
        AlgorithmId algorithm = switch (version.getAlgorithm()) {
            case PQ_SIGN_ML_DSA_44 -> AlgorithmId.ML_DSA_44;
            case PQ_SIGN_ML_DSA_65 -> AlgorithmId.ML_DSA_65;
            case PQ_SIGN_ML_DSA_87 -> AlgorithmId.ML_DSA_87;
            case PQ_SIGN_SLH_DSA_SHA2_128S -> AlgorithmId.SLH_DSA_SHA2_128S;
            case EC_SIGN_ED25519 -> AlgorithmId.ED25519;
            case EC_SIGN_P256_SHA256 -> AlgorithmId.ECDSA_P256;
            case EC_SIGN_P384_SHA384 -> AlgorithmId.ECDSA_P384;
            default -> throw new CryptoException("GCP KMS key version " + keyRef + " is a " + version.getAlgorithm()
                    + " key, which the crypto module does not sign with");
        };
        ASN1ObjectIdentifier pqOid = switch (algorithm) {
            case ML_DSA_44 -> NISTObjectIdentifiers.id_ml_dsa_44;
            case ML_DSA_65 -> NISTObjectIdentifiers.id_ml_dsa_65;
            case ML_DSA_87 -> NISTObjectIdentifiers.id_ml_dsa_87;
            case SLH_DSA_SHA2_128S -> NISTObjectIdentifiers.id_slh_dsa_sha2_128s;
            default -> null;
        };
        if (pqOid == null) {
            PublicKey key = client.getPublicKey(keyRef);
            requireChecksum(key.getPem().getBytes(java.nio.charset.StandardCharsets.UTF_8), key.getPemCrc32C().getValue(),
                    "public key of " + keyRef);
            return new Remote(algorithm, pem(key.getPem()));
        }
        // Post-quantum public keys are exported in the raw FIPS 204/205 encoding only.
        PublicKey key = client.getPublicKey(GetPublicKeyRequest.newBuilder().setName(keyRef)
                .setPublicKeyFormat(PublicKey.PublicKeyFormat.NIST_PQC).build());
        byte[] raw = key.getPublicKey().getData().toByteArray();
        requireChecksum(raw, key.getPublicKey().getCrc32CChecksum().getValue(), "public key of " + keyRef);
        try {
            return new Remote(algorithm, new SubjectPublicKeyInfo(new AlgorithmIdentifier(pqOid), raw).getEncoded());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    byte[] sign(String keyRef, Remote remote, byte[] message) {
        AsymmetricSignRequest.Builder request = AsymmetricSignRequest.newBuilder().setName(keyRef);
        boolean digested = switch (remote.algorithm()) {
            case ECDSA_P256 -> {
                byte[] digest = AwsKmsKeySource.digest("SHA-256", message);
                request.setDigest(Digest.newBuilder().setSha256(ByteString.copyFrom(digest)))
                        .setDigestCrc32C(Int64Value.of(crc32c(digest)));
                yield true;
            }
            case ECDSA_P384 -> {
                byte[] digest = AwsKmsKeySource.digest("SHA-384", message);
                request.setDigest(Digest.newBuilder().setSha384(ByteString.copyFrom(digest)))
                        .setDigestCrc32C(Int64Value.of(crc32c(digest)));
                yield true;
            }
            default -> {
                request.setData(ByteString.copyFrom(message)).setDataCrc32C(Int64Value.of(crc32c(message)));
                yield false;
            }
        };
        AsymmetricSignResponse response = client.asymmetricSign(request.build());
        if (!keyRef.equals(response.getName())) {
            throw new CryptoException("GCP KMS answered for " + response.getName() + ", not " + keyRef);
        }
        if (digested ? !response.getVerifiedDigestCrc32C() : !response.getVerifiedDataCrc32C()) {
            throw new CryptoException("GCP KMS did not confirm the checksum of the signed " + (digested ? "digest" : "data")
                    + " for " + keyRef);
        }
        byte[] signature = response.getSignature().toByteArray();
        requireChecksum(signature, response.getSignatureCrc32C().getValue(), "signature of " + keyRef);
        return signature;
    }

    static long crc32c(byte[] data) {
        CRC32C crc = new CRC32C();
        crc.update(data);
        return crc.getValue();
    }

    private static void requireChecksum(byte[] data, long expected, String what) {
        if (crc32c(data) != expected) {
            throw new CryptoException("The " + what + " arrived damaged (CRC32C mismatch)");
        }
    }

    static byte[] pem(String pem) {
        return Base64.getDecoder().decode(pem.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", ""));
    }
}
