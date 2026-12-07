package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DocumentSigner;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.shared.ProductionMode;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers;
import org.bouncycastle.asn1.ess.ESSCertIDv2;
import org.bouncycastle.asn1.ess.SigningCertificateV2;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.sec.SECObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.IssuerSerial;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.SignerInformationStore;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PAdES baseline signatures on the PDFs the register issues: SubFilter {@code ETSI.CAdES.detached}, a CMS signature
 * whose signed attributes are content type, message digest and the ESS signing-certificate-v2 (and no signing-time,
 * which PAdES moves to the signature dictionary), the whole certificate chain, and with a timestamp authority
 * configured an RFC 3161 signature timestamp (PAdES-B-T).
 *
 * <p>The algorithm follows the certificate's key: RSA (PKCS#1 v1.5 with SHA-256; at least 3072 bits in production),
 * ECDSA P-256 with SHA-256 or ECDSA P-384 with SHA-384; it must be one the {@code document-signature} policy accepts.
 * Ed25519 and ML-DSA are not offered: the EU reference validator (DSS, ETSI TS 119 312 rules) does not authorise EdDSA
 * for signature creation, and PDF readers and the eIDAS validation rules do not accept ML-DSA in PDF signatures yet.
 * Every signature is verified against the certificate before the document leaves, so a key that does not belong to the
 * certificate never produces a document.
 */
@Service
class PadesDocumentSigner implements DocumentSigner, ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PadesDocumentSigner.class);
    private static final Provider BC = new BouncyCastleProvider();
    private static final SecureRandom RANDOM = new SecureRandom();
    static final int RSA_MINIMUM_BITS = 2048;
    static final int RSA_PRODUCTION_BITS = 3072;

    /** The certificate chain, its algorithm, and the key: in memory (PKCS#12) or the registry's active key. */
    record Material(AlgorithmId algorithm, List<X509Certificate> chain, SigningKey softwareKey) {
        X509Certificate leaf() {
            return chain.getFirst();
        }

        String custody() {
            return softwareKey != null ? "PKCS#12 file" : "crypto key registry";
        }
    }

    private final DocumentSigningProperties properties;
    private final KeyRegistry registry;
    private final CryptoPolicy policy;
    private final ProductionMode productionMode;
    private final Rfc3161Client tsa;
    private final Material material;
    private final String loadError;
    private final AtomicBoolean unsignedLogged = new AtomicBoolean();

    PadesDocumentSigner(DocumentSigningProperties properties, KeyRegistry registry, CryptoPolicy policy,
                        Environment environment, MeterRegistry meters) {
        this.properties = properties;
        this.registry = registry;
        this.policy = policy;
        this.productionMode = ProductionMode.of(environment);
        this.tsa = properties.getTsaUrl() == null || properties.getTsaUrl().isBlank() ? null
                : new Rfc3161Client(URI.create(properties.getTsaUrl().trim()), properties.getTsaDigest(),
                properties.getTsaTimeout(), certificates(properties.getTsaTrust()));
        Material loaded = null;
        String error = null;
        try {
            loaded = load(properties);
        } catch (RuntimeException e) {
            error = e.getMessage();
            log.error("Document signing is not usable, registry PDFs will be rendered UNSIGNED: {}", error);
        }
        this.material = loaded;
        this.loadError = error;
        Gauge.builder("registerwerk_docsig_configured", this, s -> s.usable().isEmpty() ? 1 : 0)
                .description("1 if registry PDFs are signed, 0 if they are rendered unsigned")
                .register(meters);
    }

    // ── configuration ──────────────────────────────────────────────────────────────────────────────────────────────

    private static Material load(DocumentSigningProperties p) {
        boolean keystore = p.getKeystorePath() != null && !p.getKeystorePath().isBlank();
        boolean chain = p.getCertificateChain() != null && !p.getCertificateChain().isBlank();
        if (keystore && chain) {
            throw new IllegalStateException("Set registerwerk.docsig.keystore-path or registerwerk.docsig.certificate-chain, "
                    + "not both");
        }
        if (keystore) {
            return fromKeystore(p);
        }
        if (chain) {
            List<X509Certificate> certificates = certificates(p.getCertificateChain());
            if (certificates.isEmpty()) {
                throw new IllegalStateException(p.getCertificateChain() + " holds no certificate");
            }
            return new Material(algorithmOf(certificates.getFirst()), certificates, null);
        }
        return null;
    }

    private static Material fromKeystore(DocumentSigningProperties p) {
        try (InputStream in = Files.newInputStream(Path.of(p.getKeystorePath()))) {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(in, p.getKeystorePassword().toCharArray());
            char[] password = p.getKeyPassword() == null || p.getKeyPassword().isBlank()
                    ? p.getKeystorePassword().toCharArray() : p.getKeyPassword().toCharArray();
            PrivateKey key = (PrivateKey) keyStore.getKey(p.getKeyAlias(), password);
            Certificate[] chain = keyStore.getCertificateChain(p.getKeyAlias());
            if (key == null || chain == null || chain.length == 0) {
                throw new IllegalStateException("No private key with a certificate chain under alias '" + p.getKeyAlias()
                        + "' in " + p.getKeystorePath());
            }
            List<X509Certificate> certificates = new ArrayList<>();
            for (Certificate c : chain) {
                certificates.add((X509Certificate) c);
            }
            AlgorithmId algorithm = algorithmOf(certificates.getFirst());
            return new Material(algorithm, certificates, softwareKey(algorithm, key));
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("The document-signing keystore " + p.getKeystorePath() + " cannot be read: "
                    + e.getMessage(), e);
        }
    }

    private static SigningKey softwareKey(AlgorithmId algorithm, PrivateKey key) {
        return new SigningKey() {
            @Override
            public String kid() {
                return "docsig-keystore";
            }

            @Override
            public AlgorithmId algorithm() {
                return algorithm;
            }

            @Override
            public byte[] sign(byte[] message) {
                try {
                    Signature signature = Jca.signature(algorithm);
                    signature.initSign(key);
                    signature.update(message);
                    return signature.sign();
                } catch (GeneralSecurityException e) {
                    throw new CryptoException("Document signature failed", e);
                }
            }
        };
    }

    static List<X509Certificate> certificates(String pemPath) {
        if (pemPath == null || pemPath.isBlank()) {
            return List.of();
        }
        try (InputStream in = Files.newInputStream(Path.of(pemPath.trim()))) {
            List<X509Certificate> certificates = new ArrayList<>();
            for (Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                certificates.add((X509Certificate) c);
            }
            return certificates;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("The certificates in " + pemPath + " cannot be read: " + e.getMessage(), e);
        }
    }

    /** The signature algorithm a certificate's key implies; refuses keys a PDF signature here does not use. */
    static AlgorithmId algorithmOf(X509Certificate certificate) {
        AlgorithmIdentifier key = SubjectPublicKeyInfo.getInstance(certificate.getPublicKey().getEncoded()).getAlgorithm();
        ASN1ObjectIdentifier oid = key.getAlgorithm();
        if (oid.equals(PKCSObjectIdentifiers.rsaEncryption)) {
            int bits = ((RSAPublicKey) certificate.getPublicKey()).getModulus().bitLength();
            if (bits < RSA_MINIMUM_BITS) {
                throw new IllegalStateException("The document-signing certificate has a " + bits + "-bit RSA key; at least "
                        + RSA_MINIMUM_BITS + " (" + RSA_PRODUCTION_BITS + " in production)");
            }
            return AlgorithmId.RSA_PKCS1_SHA256;
        }
        if (oid.equals(X9ObjectIdentifiers.id_ecPublicKey)) {
            ASN1Encodable curve = key.getParameters();
            if (SECObjectIdentifiers.secp256r1.equals(curve)) {
                return AlgorithmId.ECDSA_P256;
            }
            if (SECObjectIdentifiers.secp384r1.equals(curve)) {
                return AlgorithmId.ECDSA_P384;
            }
        }
        if (oid.equals(EdECObjectIdentifiers.id_Ed25519)) {
            throw new IllegalStateException("The document-signing certificate has an Ed25519 key: the EU validation rules "
                    + "(ETSI TS 119 312, as applied by EU DSS) do not authorise EdDSA for PDF signatures; use ECDSA P-384");
        }
        throw new IllegalStateException("The document-signing certificate has a key PDF signatures here do not use ("
                + oid + "); supported are RSA and ECDSA P-256 and P-384");
    }

    // ── state ──────────────────────────────────────────────────────────────────────────────────────────────────────

    /** Why the next document would not be signed; empty when it will be. */
    List<String> usable() {
        if (material == null) {
            return List.of(loadError != null ? loadError
                    : "no document-signing certificate is configured (registerwerk.docsig.keystore-path or "
                    + "registerwerk.docsig.certificate-chain)");
        }
        List<String> problems = new ArrayList<>();
        AlgorithmId algorithm = material.algorithm();
        if (!policy.purpose(CryptoPurpose.DOCUMENT_SIGNATURE).accepts(List.of(algorithm))) {
            problems.add("the document-signature policy does not accept " + algorithm.id());
        }
        if (policy.state(algorithm) == AlgorithmState.BROKEN) {
            problems.add(algorithm.id() + " is marked BROKEN");
        }
        if (algorithm == AlgorithmId.RSA_PKCS1_SHA256 && productionMode.enabled()
                && ((RSAPublicKey) material.leaf().getPublicKey()).getModulus().bitLength() < RSA_PRODUCTION_BITS) {
            problems.add("production mode needs an RSA key of at least " + RSA_PRODUCTION_BITS + " bits");
        }
        boolean[] usage = material.leaf().getKeyUsage();
        if (usage != null && !usage[0] && !usage[1]) {
            problems.add("the certificate's key usage allows neither digitalSignature nor nonRepudiation");
        }
        try {
            material.leaf().checkValidity();
        } catch (GeneralSecurityException e) {
            problems.add("the certificate is not valid now (" + e.getMessage() + ")");
        }
        if (material.softwareKey() == null) {
            try {
                if (registry.activeSigningKey(CryptoPurpose.DOCUMENT_SIGNATURE, algorithm).isEmpty()) {
                    problems.add("the key registry has no ACTIVE document-signature " + algorithm.id() + " key");
                }
            } catch (RuntimeException e) {
                problems.add("the document-signature key cannot be opened: " + e.getMessage());
            }
        }
        return problems;
    }

    @Override
    public boolean isConfigured() {
        boolean configured = usable().isEmpty();
        if (!configured && unsignedLogged.compareAndSet(false, true)) {
            log.error("Registry document rendered UNSIGNED: {} (further occurrences are not logged)",
                    String.join("; ", usable()));
        }
        return configured;
    }

    @Override
    public String claim() {
        if (material == null) {
            return "";
        }
        return (tsa != null ? "PAdES-B-T" : "PAdES-B-B") + ", " + label(material.algorithm());
    }

    static String label(AlgorithmId algorithm) {
        return switch (algorithm) {
            case RSA_PKCS1_SHA256 -> "RSA";
            case ECDSA_P256 -> "ECDSA P-256";
            case ECDSA_P384 -> "ECDSA P-384";
            default -> algorithm.id();
        };
    }

    @Override
    public String signerDescription() {
        return material != null ? material.leaf().getSubjectX500Principal().getName() : "";
    }

    // ── start-up ───────────────────────────────────────────────────────────────────────────────────────────────────

    @Override
    public void run(ApplicationArguments args) {
        check(productionMode.enabled());
    }

    /**
     * Production must not silently issue unsigned register documents: unless {@code registerwerk.docsig.allow-unsigned}
     * acknowledges it, an unusable signer refuses start-up. A usable one signs a test document here, so a key that does
     * not belong to the certificate is found at start-up rather than at the first statement.
     */
    void check(boolean production) {
        List<String> problems = new ArrayList<>(usable());
        if (problems.isEmpty()) {
            try {
                proveKey();
                log.info("Document signing: {} with {}, certificate {}{}", claim(), material.custody(), signerDescription(),
                        tsa != null ? ", timestamps from " + tsa.url() : "");
                if (production && material.softwareKey() != null) {
                    log.warn("Document signing uses a private key loaded from a PKCS#12 file into the backend; a key in "
                            + "an HSM or KMS (registerwerk.docsig.certificate-chain) keeps it out of the process");
                }
                return;
            } catch (RuntimeException e) {
                problems.add(e.getMessage());
            }
        }
        String message = "Document signing is not usable, register documents would be rendered UNSIGNED: "
                + String.join("; ", problems);
        if (production && !properties.isAllowUnsigned()) {
            throw new IllegalStateException(message + ". Fix it, or set registerwerk.docsig.allow-unsigned=true to "
                    + "acknowledge unsigned register documents explicitly.");
        }
        if (material != null || loadError != null || production) {
            log.warn(message);
        } else {
            log.info("registerwerk.docsig is not configured: registry PDFs are rendered UNSIGNED (expected in dev/demo)");
        }
    }

    private void proveKey() {
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        byte[] signature = key().sign(challenge);
        if (!verifies(material.algorithm(), material.leaf(), challenge, signature)) {
            throw new CryptoException("the document-signature key does not belong to the certificate "
                    + signerDescription());
        }
    }

    private static boolean verifies(AlgorithmId algorithm, X509Certificate certificate, byte[] message, byte[] signature) {
        try {
            Signature verifier = Jca.signature(algorithm);
            verifier.initVerify(certificate.getPublicKey());
            verifier.update(message);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private SigningKey key() {
        if (material.softwareKey() != null) {
            return material.softwareKey();
        }
        return registry.activeSigningKey(CryptoPurpose.DOCUMENT_SIGNATURE, material.algorithm())
                .orElseThrow(() -> new CryptoException("No ACTIVE document-signature " + material.algorithm().id() + " key"));
    }

    // ── signing ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Override
    public byte[] signPdf(byte[] unsignedPdf, String reason) {
        List<String> problems = usable();
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Document signing is not usable: " + String.join("; ", problems));
        }
        try (PDDocument document = Loader.loadPDF(unsignedPdf); SignatureOptions options = new SignatureOptions()) {
            PDSignature signature = new PDSignature();
            signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            signature.setSubFilter(PDSignature.SUBFILTER_ETSI_CADES_DETACHED);
            signature.setName(signerDescription());
            signature.setReason(reason);
            signature.setSignDate(Calendar.getInstance());
            options.setPreferredSignatureSize(properties.getSignatureSize());
            document.addSignature(signature, content -> cms(content.readAllBytes()), options);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.saveIncremental(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("PDF signing failed: " + e.getMessage(), e);
        }
    }

    /** The CMS SignedData (detached) over the PDF's signed byte ranges, timestamped when a TSA is configured. */
    byte[] cms(byte[] content) throws IOException {
        X509Certificate leaf = material.leaf();
        try {
            CMSSignedDataGenerator generator = new CMSSignedDataGenerator();
            generator.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                    new JcaDigestCalculatorProviderBuilder().setProvider(BC).build())
                    .setSignedAttributeGenerator(new PadesSignedAttributes(signingCertificateV2(leaf)))
                    .build(contentSigner(material.algorithm(), key()), leaf));
            generator.addCertificates(new JcaCertStore(material.chain()));
            CMSSignedData signed = generator.generate(new CMSProcessableByteArray(content), false);
            SignerInformation signer = signed.getSignerInfos().getSigners().iterator().next();
            if (!signer.verify(new JcaSimpleSignerInfoVerifierBuilder().setProvider(BC).build(leaf))) {
                throw new CryptoException("The document signature does not verify against the certificate "
                        + signerDescription() + ": the signing key does not belong to it");
            }
            if (tsa != null) {
                signed = CMSSignedData.replaceSigners(signed, new SignerInformationStore(timestamped(signer)));
            }
            return signed.getEncoded();
        } catch (CryptoException e) {
            throw new IOException(e.getMessage(), e);
        } catch (Exception e) {
            throw new IOException("CMS signing failed: " + e.getMessage(), e);
        }
    }

    private SignerInformation timestamped(SignerInformation signer) throws IOException {
        byte[] token = tsa.timestamp(signer.getSignature());
        Attribute timestamp = new Attribute(PKCSObjectIdentifiers.id_aa_signatureTimeStampToken,
                new DERSet(ASN1Primitive.fromByteArray(token)));
        AttributeTable unsigned = signer.getUnsignedAttributes() != null
                ? signer.getUnsignedAttributes().add(timestamp.getAttrType(), timestamp.getAttrValues().getObjectAt(0))
                : new AttributeTable(timestamp);
        return SignerInformation.replaceUnsignedAttributes(signer, unsigned);
    }

    /** ESS signing-certificate-v2: the SHA-256 hash of the signing certificate and its issuer and serial number. */
    static AttributeTable signingCertificateV2(X509Certificate certificate) throws GeneralSecurityException {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
        IssuerSerial issuerSerial = new IssuerSerial(new GeneralNames(new GeneralName(
                X500Name.getInstance(certificate.getIssuerX500Principal().getEncoded()))), certificate.getSerialNumber());
        Attribute attribute = new Attribute(PKCSObjectIdentifiers.id_aa_signingCertificateV2,
                new DERSet(new SigningCertificateV2(new ESSCertIDv2[] {new ESSCertIDv2(hash, issuerSerial)})));
        return new AttributeTable(attribute);
    }

    private static ContentSigner contentSigner(AlgorithmId algorithm, SigningKey key) {
        AlgorithmIdentifier identifier = new DefaultSignatureAlgorithmIdentifierFinder().find(algorithm.jcaName());
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        return new ContentSigner() {
            @Override
            public AlgorithmIdentifier getAlgorithmIdentifier() {
                return identifier;
            }

            @Override
            public OutputStream getOutputStream() {
                return buffer;
            }

            @Override
            public byte[] getSignature() {
                return key.sign(buffer.toByteArray());
            }
        };
    }

    /** BC's standard signed attributes without signing-time: PAdES baseline puts the time in the signature dictionary. */
    static final class PadesSignedAttributes extends DefaultSignedAttributeTableGenerator {

        PadesSignedAttributes(AttributeTable base) {
            super(base);
        }

        @Override
        @SuppressWarnings({"rawtypes", "unchecked"})
        protected Hashtable createStandardAttributeTable(Map parameters) {
            Hashtable table = super.createStandardAttributeTable(parameters);
            table.remove(CMSAttributes.signingTime);
            return table;
        }
    }

    Optional<Material> material() {
        return Optional.ofNullable(material);
    }
}
