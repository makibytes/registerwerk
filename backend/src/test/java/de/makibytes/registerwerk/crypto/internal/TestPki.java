package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.CRLReason;
import org.bouncycastle.asn1.x509.DistributionPoint;
import org.bouncycastle.asn1.x509.DistributionPointName;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509v2CRLBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CRLConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.OutputStream;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509CRL;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A small certificate authority for the document-signing tests: a P-384 root, signer certificates for each algorithm,
 * a timestamping certificate, and a CRL. With a CRL base URL, every certificate it issues names its CRL there.
 */
final class TestPki {

    record Issued(KeyPair keys, X509Certificate certificate) {
    }

    private final AtomicLong serial = new AtomicLong(1);
    private volatile String crlUrl;
    final KeyPair rootKeys;
    final X509Certificate root;

    TestPki(String crlUrl) throws Exception {
        this.crlUrl = crlUrl;
        this.rootKeys = LocalKeys.generate(AlgorithmId.ECDSA_P384);
        X500Name name = new X500Name("CN=Registerwerk Test Root,O=Registerwerk Tests");
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name, next(), Date.from(now.minus(Duration.ofDays(2))),
                Date.from(now.plus(Duration.ofDays(3650))), name, rootKeys.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        this.root = certificate(builder);
    }

    /** From now on, issued certificates name this CRL. */
    void crlUrl(String url) {
        this.crlUrl = url;
    }

    static KeyPair rsa(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        return generator.generateKeyPair();
    }

    Issued signer(AlgorithmId algorithm) throws Exception {
        KeyPair keys = algorithm == AlgorithmId.RSA_PKCS1_SHA256 ? rsa(3072) : LocalKeys.generate(algorithm);
        return issue("CN=Registerwerk Document Signing " + algorithm.id() + ",O=Registerwerk Tests", keys,
                Instant.now().minus(Duration.ofDays(1)), Instant.now().plus(Duration.ofDays(365)),
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.nonRepudiation), null);
    }

    Issued issue(String subject, KeyPair keys, Instant notBefore, Instant notAfter, KeyUsage usage, KeyPurposeId purpose)
            throws Exception {
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(root, next(), Date.from(notBefore),
                Date.from(notAfter), new X500Name(subject), keys.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(Extension.keyUsage, true, usage);
        if (purpose != null) {
            builder.addExtension(Extension.extendedKeyUsage, true, new ExtendedKeyUsage(purpose));
        }
        if (crlUrl != null) {
            DistributionPoint point = new DistributionPoint(new DistributionPointName(new GeneralNames(
                    new GeneralName(GeneralName.uniformResourceIdentifier, crlUrl))), null, null);
            builder.addExtension(Extension.cRLDistributionPoints, false, new CRLDistPoint(new DistributionPoint[] {point}));
        }
        return new Issued(keys, certificate(builder));
    }

    Issued tsa() throws Exception {
        return issue("CN=Registerwerk Test TSA,O=Registerwerk Tests", LocalKeys.generate(AlgorithmId.ECDSA_P256),
                Instant.now().minus(Duration.ofDays(1)), Instant.now().plus(Duration.ofDays(3650)),
                new KeyUsage(KeyUsage.digitalSignature), KeyPurposeId.id_kp_timeStamping);
    }

    /** A current CRL of the root; {@code revoked} are listed as key-compromised. */
    X509CRL crl(X509Certificate... revoked) throws Exception {
        Instant now = Instant.now();
        return crl(now.minus(Duration.ofMinutes(5)), now.plus(Duration.ofDays(7)), revoked);
    }

    X509CRL crl(Instant thisUpdate, Instant nextUpdate, X509Certificate... revoked) throws Exception {
        Instant now = Instant.now();
        X509v2CRLBuilder builder = new X509v2CRLBuilder(X500Name.getInstance(root.getSubjectX500Principal().getEncoded()),
                Date.from(thisUpdate));
        builder.setNextUpdate(Date.from(nextUpdate));
        for (X509Certificate certificate : revoked) {
            builder.addCRLEntry(certificate.getSerialNumber(), Date.from(now.minus(Duration.ofMinutes(1))),
                    CRLReason.keyCompromise);
        }
        return new JcaX509CRLConverter().getCRL(builder.build(rootSigner()));
    }

    Path pkcs12(Issued issued, Path file, String password) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry("docsig", issued.keys().getPrivate(), password.toCharArray(),
                new Certificate[] {issued.certificate(), root});
        try (OutputStream out = Files.newOutputStream(file)) {
            store.store(out, password.toCharArray());
        }
        return file;
    }

    static Path pem(Path file, X509Certificate... certificates) throws Exception {
        StringWriter pem = new StringWriter();
        for (X509Certificate certificate : certificates) {
            pem.append("-----BEGIN CERTIFICATE-----\n")
                    .append(Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                            .encodeToString(certificate.getEncoded()))
                    .append("\n-----END CERTIFICATE-----\n");
        }
        Files.writeString(file, pem.toString());
        return file;
    }

    List<X509Certificate> chain(Issued issued) {
        return List.of(issued.certificate(), root);
    }

    private ContentSigner rootSigner() throws Exception {
        return new JcaContentSignerBuilder("SHA384withECDSA").build(rootKeys.getPrivate());
    }

    private X509Certificate certificate(JcaX509v3CertificateBuilder builder) throws Exception {
        return new JcaX509CertificateConverter().getCertificate(builder.build(rootSigner()));
    }

    private BigInteger next() {
        return BigInteger.valueOf(System.nanoTime()).shiftLeft(16).add(BigInteger.valueOf(serial.getAndIncrement()));
    }
}
