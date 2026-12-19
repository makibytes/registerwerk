package de.makibytes.registerwerk.audit.internal;

import com.google.cloud.kms.v1.AsymmetricSignRequest;
import com.google.cloud.kms.v1.CryptoKeyVersion;
import com.google.cloud.kms.v1.GetPublicKeyRequest;
import com.google.cloud.kms.v1.KeyManagementServiceClient;
import com.google.protobuf.ByteString;
import jakarta.annotation.PreDestroy;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Base64;

/**
 * Hybrid audit signing with two Google Cloud KMS keys: an {@code EC_SIGN_ED25519} and a
 * {@code PQ_SIGN_ML_DSA_65} key version. Both sign the raw message.
 *
 * <p>Activate with {@code registerwerk.audit.signing.provider=GCP_KMS},
 * {@code registerwerk.audit.signing.gcp-kms.key-version} (Ed25519) and
 * {@code …gcp-kms.ml-dsa-key-version} (ML-DSA-65), full resource names
 * {@code projects/P/locations/L/keyRings/R/cryptoKeys/K/cryptoKeyVersions/V}; credentials come from
 * Application Default Credentials or GKE Workload Identity.
 */
@Component
@ConditionalOnProperty(name = "registerwerk.audit.signing.provider", havingValue = "GCP_KMS")
class GcpKmsSigningKeyProvider extends HybridSigningKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(GcpKmsSigningKeyProvider.class);

    private final String ed25519Version;
    private final String mlDsaVersion;
    private final KeyManagementServiceClient client;
    private final Instant createdAt;

    GcpKmsSigningKeyProvider(
            @Value("${registerwerk.audit.signing.gcp-kms.key-version:}") String ed25519Version,
            @Value("${registerwerk.audit.signing.gcp-kms.ml-dsa-key-version:}") String mlDsaVersion) {
        require(ed25519Version, "registerwerk.audit.signing.gcp-kms.key-version");
        require(mlDsaVersion, "registerwerk.audit.signing.gcp-kms.ml-dsa-key-version");
        this.ed25519Version = ed25519Version;
        this.mlDsaVersion = mlDsaVersion;
        // One client for the provider's lifetime: signing runs on every audited request.
        try {
            this.client = KeyManagementServiceClient.create();
        } catch (IOException e) {
            throw new UncheckedIOException("GCP KMS client creation failed", e);
        }
        byte[] ed25519 = decodeSubjectPublicKeyInfoPem(client.getPublicKey(ed25519Version).getPem());
        // ML-DSA keys are only exported in an explicit format; NIST_PQC is the raw FIPS 204 encoding.
        byte[] rawMlDsa = client.getPublicKey(GetPublicKeyRequest.newBuilder()
                .setName(mlDsaVersion)
                .setPublicKeyFormat(com.google.cloud.kms.v1.PublicKey.PublicKeyFormat.NIST_PQC)
                .build()).getPublicKey().getData().toByteArray();
        usePublicKeys(ed25519, mlDsa65SubjectPublicKeyInfo(rawMlDsa));
        Instant first = created(client.getCryptoKeyVersion(ed25519Version));
        Instant second = created(client.getCryptoKeyVersion(mlDsaVersion));
        this.createdAt = first.isBefore(second) ? first : second;
        log.info("Audit signing with GCP KMS keys {} and {}", ed25519Version, mlDsaVersion);
    }

    private static void require(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property + " is required when registerwerk.audit.signing.provider=GCP_KMS");
        }
    }

    private static Instant created(CryptoKeyVersion version) {
        return Instant.ofEpochSecond(version.getCreateTime().getSeconds(), version.getCreateTime().getNanos());
    }

    @PreDestroy
    void close() {
        client.close();
    }

    @Override
    public String custody() { return "GCP_KMS"; }

    @Override
    public String ed25519KeyReference() { return ed25519Version; }

    @Override
    public String mlDsa65KeyReference() { return mlDsaVersion; }

    @Override
    public String name() {
        return "GCP_KMS_ED25519_ML_DSA_65";
    }

    @Override
    protected byte[] signEd25519(byte[] data) {
        return signRaw(ed25519Version, data);
    }

    @Override
    protected byte[] signMlDsa65(byte[] data) {
        return signRaw(mlDsaVersion, data);
    }

    /** Pure Ed25519 and ML-DSA sign the message itself, so the request carries data, not a digest. */
    private byte[] signRaw(String keyVersion, byte[] data) {
        return client.asymmetricSign(AsymmetricSignRequest.newBuilder()
                .setName(keyVersion)
                .setData(ByteString.copyFrom(data))
                .build()).getSignature().toByteArray();
    }

    @Override
    public Instant createdAt() {
        return createdAt;
    }

    static byte[] decodeSubjectPublicKeyInfoPem(String pem) {
        String base64 = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }

    static byte[] mlDsa65SubjectPublicKeyInfo(byte[] raw) {
        try {
            return new SubjectPublicKeyInfo(new AlgorithmIdentifier(NISTObjectIdentifiers.id_ml_dsa_65), raw)
                    .getEncoded();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
