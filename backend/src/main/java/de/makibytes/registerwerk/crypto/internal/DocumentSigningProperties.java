package de.makibytes.registerwerk.crypto.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Where the document-signing certificate and key come from ({@code registerwerk.docsig}), and the timestamp authority.
 *
 * <p>Two ways to provide the key: a PKCS#12 file holding key and certificate chain ({@code keystore-path}, the private
 * key in the backend's memory), or a certificate chain alone ({@code certificate-chain}, PEM, leaf first) whose key is
 * the active {@code document-signature} key of the crypto key registry, so it can live in a PKCS#11 token or a cloud
 * KMS. Setting both is refused.
 */
@Component
@ConfigurationProperties(prefix = "registerwerk.docsig")
public class DocumentSigningProperties {

    private String keystorePath = "";
    private String keystorePassword = "";
    private String keyAlias = "";
    private String keyPassword = "";
    /** PEM certificate chain, leaf first, of a key held in the crypto key registry. */
    private String certificateChain = "";
    /** Production may render unsigned documents only with this acknowledgement. */
    private boolean allowUnsigned;
    /** RFC 3161 timestamp authority; when set every signature carries a signature timestamp (PAdES-B-T). */
    private String tsaUrl = "";
    /** Digest of the timestamp request: sha256, sha384 or sha512. */
    private String tsaDigest = "sha256";
    private Duration tsaTimeout = Duration.ofSeconds(10);
    /** PEM certificates the TSA certificate must chain to; blank accepts the certificate the TSA sends. */
    private String tsaTrust = "";
    /** Bytes reserved in the PDF for the CMS signature (certificates and timestamp token included). */
    private int signatureSize = 32_768;

    public String getKeystorePath() { return keystorePath; }
    public void setKeystorePath(String keystorePath) { this.keystorePath = keystorePath; }
    public String getKeystorePassword() { return keystorePassword; }
    public void setKeystorePassword(String keystorePassword) { this.keystorePassword = keystorePassword; }
    public String getKeyAlias() { return keyAlias; }
    public void setKeyAlias(String keyAlias) { this.keyAlias = keyAlias; }
    public String getKeyPassword() { return keyPassword; }
    public void setKeyPassword(String keyPassword) { this.keyPassword = keyPassword; }
    public String getCertificateChain() { return certificateChain; }
    public void setCertificateChain(String certificateChain) { this.certificateChain = certificateChain; }
    public boolean isAllowUnsigned() { return allowUnsigned; }
    public void setAllowUnsigned(boolean allowUnsigned) { this.allowUnsigned = allowUnsigned; }
    public String getTsaUrl() { return tsaUrl; }
    public void setTsaUrl(String tsaUrl) { this.tsaUrl = tsaUrl; }
    public String getTsaDigest() { return tsaDigest; }
    public void setTsaDigest(String tsaDigest) { this.tsaDigest = tsaDigest; }
    public Duration getTsaTimeout() { return tsaTimeout; }
    public void setTsaTimeout(Duration tsaTimeout) { this.tsaTimeout = tsaTimeout; }
    public String getTsaTrust() { return tsaTrust; }
    public void setTsaTrust(String tsaTrust) { this.tsaTrust = tsaTrust; }
    public int getSignatureSize() { return signatureSize; }
    public void setSignatureSize(int signatureSize) { this.signatureSize = signatureSize; }
}
