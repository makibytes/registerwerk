package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DocumentSigner;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.shared.ProductionMode;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1InputStream;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.cms.ContentInfo;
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
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.SignerInformationStore;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.bouncycastle.tsp.TimeStampToken;
import org.bouncycastle.util.Store;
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
import java.nio.ByteBuffer;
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
import java.time.Clock;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PAdES baseline signatures on the PDFs the register issues: SubFilter {@code ETSI.CAdES.detached}, a CMS signature
 * whose signed attributes are content type, message digest and the ESS signing-certificate-v2 (and no signing-time,
 * which PAdES moves to the signature dictionary), and the whole certificate chain. With a timestamp authority the
 * signature gets an RFC 3161 signature timestamp (B-T); B-LT then adds a document security store with the certificates
 * and revocation lists a validator needs later, and B-LTA a document timestamp over all of it.
 *
 * <p>The key is either in a PKCS#12 file, or, without one, the crypto key registry's active {@code document-signature}
 * key for the algorithm the policy produces, with the certificate attached to that key: then the key can live in a
 * PKCS#11 token or a cloud KMS, and activating a new key switches key and certificate together.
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
    private static final COSName DSS = COSName.getPDFName("DSS");
    private static final COSName CERTS = COSName.getPDFName("Certs");
    private static final COSName CRLS = COSName.getPDFName("CRLs");
    private static final COSName ETSI_RFC3161 = COSName.getPDFName("ETSI.RFC3161");

    /** PAdES baseline levels (ETSI EN 319 142-1), each including the ones before it. */
    enum Level {
        B_B("PAdES-B-B"), B_T("PAdES-B-T"), B_LT("PAdES-B-LT"), B_LTA("PAdES-B-LTA");

        final String label;

        Level(String label) {
            this.label = label;
        }

        boolean atLeast(Level other) {
            return compareTo(other) >= 0;
        }

        static Level of(String configured, boolean timestamps) {
            if (configured == null || configured.isBlank()) {
                return timestamps ? B_T : B_B;
            }
            String normalised = configured.trim().toUpperCase(Locale.ROOT).replace("PADES-", "").replace('-', '_');
            Level level;
            try {
                level = valueOf(normalised);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("registerwerk.docsig.level must be B-B, B-T, B-LT or B-LTA, not '"
                        + configured + "'");
            }
            if (level.atLeast(B_T) && !timestamps) {
                throw new IllegalStateException("registerwerk.docsig.level=" + level.label.substring(6)
                        + " needs a timestamp authority (registerwerk.docsig.tsa-url)");
            }
            return level;
        }
    }

    /** The certificate chain, its algorithm, and the key: from the PKCS#12 file or the registry's active key. */
    record Material(AlgorithmId algorithm, List<X509Certificate> chain, SigningKey key, String custody) {
        X509Certificate leaf() {
            return chain.getFirst();
        }
    }

    /** What the next document is signed with, or why it would not be; {@code attempted}: something is configured. */
    private record Resolved(Material material, String problem, boolean attempted) {
    }

    private record ParsedChain(String pem, List<X509Certificate> certificates) {
    }

    private final DocumentSigningProperties properties;
    private final KeyRegistry registry;
    private final CryptoKeyRepository keys;
    private final CryptoPolicy policy;
    private final ProductionMode productionMode;
    private final Rfc3161Client tsa;
    private final Level level;
    private final CrlSource crls;
    private final Material keystore;
    private final String keystoreError;
    private final AtomicBoolean unsignedLogged = new AtomicBoolean();
    private volatile ParsedChain registryChain;

    PadesDocumentSigner(DocumentSigningProperties properties, KeyRegistry registry, CryptoKeyRepository keys,
                        CryptoPolicy policy, Environment environment, MeterRegistry meters) {
        this.properties = properties;
        this.registry = registry;
        this.keys = keys;
        this.policy = policy;
        this.productionMode = ProductionMode.of(environment);
        this.tsa = blank(properties.getTsaUrl()) ? null
                : new Rfc3161Client(URI.create(properties.getTsaUrl().trim()), properties.getTsaDigest(),
                properties.getTsaTimeout(), certificates(properties.getTsaTrust()));
        this.level = Level.of(properties.getLevel(), tsa != null);
        this.crls = level.atLeast(Level.B_LT)
                ? new CrlSource(properties.getTsaTimeout(), properties.getCrlMaxAge(), Clock.systemUTC()) : null;
        Material loaded = null;
        String error = null;
        if (!blank(properties.getKeystorePath())) {
            try {
                loaded = fromKeystore(properties);
            } catch (RuntimeException e) {
                error = e.getMessage();
                log.error("Document signing is not usable, registry PDFs will be rendered UNSIGNED: {}", error);
            }
        }
        this.keystore = loaded;
        this.keystoreError = error;
        Gauge.builder("registerwerk_docsig_configured", this, s -> s.usable().isEmpty() ? 1 : 0)
                .description("1 if registry PDFs are signed, 0 if they are rendered unsigned")
                .register(meters);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    // ── key and certificate ────────────────────────────────────────────────────────────────────────────────────────

    private static Material fromKeystore(DocumentSigningProperties p) {
        try (InputStream in = Files.newInputStream(Path.of(p.getKeystorePath()))) {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(in, p.getKeystorePassword().toCharArray());
            char[] password = blank(p.getKeyPassword())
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
            return new Material(algorithm, certificates, softwareKey(algorithm, key), "PKCS#12 file");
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

    /**
     * The registry's active key for the algorithm the policy produces, and the certificate attached to it. Asked
     * afresh for every document, so an activation or a renewed certificate takes effect without a restart.
     */
    private Resolved fromRegistry() {
        List<AlgorithmId> produce = policy.purpose(CryptoPurpose.DOCUMENT_SIGNATURE).produce();
        if (produce.size() != 1) {
            return new Resolved(null, "the document-signature policy must produce with one algorithm, not " + produce, true);
        }
        AlgorithmId algorithm = produce.getFirst();
        SigningKey key;
        CryptoKey row;
        try {
            key = registry.activeSigningKey(CryptoPurpose.DOCUMENT_SIGNATURE, algorithm).orElse(null);
            if (key == null) {
                return new Resolved(null, "no document-signing key: neither registerwerk.docsig.keystore-path nor an "
                        + "ACTIVE document-signature " + algorithm.id() + " key in the key registry", false);
            }
            row = keys.findByKid(key.kid()).orElse(null);
        } catch (RuntimeException e) {
            return new Resolved(null, "the document-signature key cannot be opened: " + e.getMessage(), true);
        }
        if (row == null || blank(row.getCertificateChain())) {
            return new Resolved(null, "the active document-signature key " + key.kid() + " has no certificate "
                    + "(POST /api/v1/admin/crypto/keys/" + key.kid() + "/certificate)", true);
        }
        List<X509Certificate> chain;
        try {
            chain = parsedRegistryChain(row.getCertificateChain());
        } catch (RuntimeException e) {
            return new Resolved(null, "the certificate of key " + key.kid() + " cannot be read: " + e.getMessage(), true);
        }
        AlgorithmId implied;
        try {
            implied = algorithmOf(chain.getFirst());
        } catch (IllegalStateException e) {
            return new Resolved(null, e.getMessage(), true);
        }
        if (implied != algorithm) {
            return new Resolved(null, "the certificate of key " + key.kid() + " is for " + implied.id() + ", the key is "
                    + algorithm.id(), true);
        }
        return new Resolved(new Material(algorithm, chain, key, "key registry, key " + key.kid() + " (" + row.getProvider()
                + ")"), null, true);
    }

    private List<X509Certificate> parsedRegistryChain(String pem) {
        ParsedChain cached = registryChain;
        if (cached != null && cached.pem().equals(pem)) {
            return cached.certificates();
        }
        List<X509Certificate> parsed = Certificates.parse(pem);
        registryChain = new ParsedChain(pem, parsed);
        return parsed;
    }

    private Resolved resolve() {
        if (!blank(properties.getKeystorePath())) {
            return keystore != null ? new Resolved(keystore, null, true) : new Resolved(null, keystoreError, true);
        }
        return fromRegistry();
    }

    static List<X509Certificate> certificates(String pemPath) {
        if (blank(pemPath)) {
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

    /** Why the certificate's key usage does not allow document signatures, or null. */
    static String usageProblem(X509Certificate certificate) {
        boolean[] usage = certificate.getKeyUsage();
        return usage != null && !usage[0] && !usage[1]
                ? "the certificate's key usage allows neither digitalSignature nor nonRepudiation" : null;
    }

    // ── state ──────────────────────────────────────────────────────────────────────────────────────────────────────

    /** Why the next document would not be signed; empty when it will be. */
    List<String> usable() {
        Resolved resolved = resolve();
        return resolved.material() == null ? List.of(resolved.problem()) : problems(resolved.material());
    }

    private List<String> problems(Material material) {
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
        String usage = usageProblem(material.leaf());
        if (usage != null) {
            problems.add(usage);
        }
        try {
            material.leaf().checkValidity();
        } catch (GeneralSecurityException e) {
            problems.add("the certificate is not valid now (" + e.getMessage() + ")");
        }
        return problems;
    }

    @Override
    public boolean isConfigured() {
        List<String> problems = usable();
        if (!problems.isEmpty() && unsignedLogged.compareAndSet(false, true)) {
            log.error("Registry document rendered UNSIGNED: {} (further occurrences are not logged)",
                    String.join("; ", problems));
        }
        return problems.isEmpty();
    }

    @Override
    public String claim() {
        Material material = resolve().material();
        return material == null ? "" : level.label + ", " + label(material.algorithm());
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
        Material material = resolve().material();
        return material != null ? Certificates.subject(material.leaf()) : "";
    }

    Level level() {
        return level;
    }

    // ── start-up ───────────────────────────────────────────────────────────────────────────────────────────────────

    @Override
    public void run(ApplicationArguments args) {
        check(productionMode.enabled());
    }

    /**
     * Production must not silently issue unsigned register documents: unless {@code registerwerk.docsig.allow-unsigned}
     * acknowledges it, an unusable signer refuses start-up. A usable one signs a test message here, so a key that does
     * not belong to the certificate is found at start-up rather than at the first statement; from B-LT on, the
     * revocation lists of the signer's chain must be reachable too.
     */
    void check(boolean production) {
        Resolved resolved = resolve();
        Material material = resolved.material();
        List<String> problems = new ArrayList<>(material == null ? List.of(resolved.problem()) : problems(material));
        if (problems.isEmpty()) {
            try {
                proveKey(material);
                if (crls != null) {
                    validationData(material.chain());
                }
                log.info("Document signing: {} with {}, certificate {}{}", claim(), material.custody(),
                        Certificates.subject(material.leaf()), tsa != null ? ", timestamps from " + tsa.url() : "");
                if (production && material.custody().startsWith("PKCS#12")) {
                    log.warn("Document signing uses a private key loaded from a PKCS#12 file into the backend; a key in "
                            + "an HSM or KMS (the crypto key registry) keeps it out of the process");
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
        if (resolved.attempted() || production) {
            log.warn(message);
        } else {
            log.info("registerwerk.docsig is not configured: registry PDFs are rendered UNSIGNED (expected in dev/demo)");
        }
    }

    private void proveKey(Material material) {
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        byte[] signature = material.key().sign(challenge);
        if (!verifies(material.algorithm(), material.leaf(), challenge, signature)) {
            throw new CryptoException("the document-signature key does not belong to the certificate "
                    + Certificates.subject(material.leaf()));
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

    // ── signing ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Override
    public byte[] signPdf(byte[] unsignedPdf, String reason) {
        Resolved resolved = resolve();
        Material material = resolved.material();
        List<String> problems = material == null ? List.of(resolved.problem()) : problems(material);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Document signing is not usable: " + String.join("; ", problems));
        }
        byte[] signed = signature(unsignedPdf, reason, material);
        if (level.atLeast(Level.B_LT)) {
            signed = withValidationData(signed);
        }
        if (level == Level.B_LTA) {
            signed = withDocumentTimestamp(signed);
        }
        return signed;
    }

    private byte[] signature(byte[] unsignedPdf, String reason, Material material) {
        try (PDDocument document = Loader.loadPDF(unsignedPdf); SignatureOptions options = new SignatureOptions()) {
            PDSignature signature = new PDSignature();
            signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            signature.setSubFilter(PDSignature.SUBFILTER_ETSI_CADES_DETACHED);
            signature.setName(Certificates.subject(material.leaf()));
            signature.setReason(reason);
            signature.setSignDate(Calendar.getInstance());
            options.setPreferredSignatureSize(properties.getSignatureSize());
            document.addSignature(signature, content -> cms(content.readAllBytes(), material), options);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.saveIncremental(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("PDF signing failed: " + e.getMessage(), e);
        }
    }

    /** The CMS SignedData (detached) over the PDF's signed byte ranges, timestamped from B-T on. */
    private byte[] cms(byte[] content, Material material) throws IOException {
        X509Certificate leaf = material.leaf();
        try {
            CMSSignedDataGenerator generator = new CMSSignedDataGenerator();
            generator.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                    new JcaDigestCalculatorProviderBuilder().setProvider(BC).build())
                    .setSignedAttributeGenerator(new PadesSignedAttributes(signingCertificateV2(leaf)))
                    .build(Certificates.contentSigner(material.algorithm(), material.key()), leaf));
            generator.addCertificates(new JcaCertStore(material.chain()));
            CMSSignedData signed = generator.generate(new CMSProcessableByteArray(content), false);
            SignerInformation signer = signed.getSignerInfos().getSigners().iterator().next();
            if (!signer.verify(new JcaSimpleSignerInfoVerifierBuilder().setProvider(BC).build(leaf))) {
                throw new CryptoException("The document signature does not verify against the certificate "
                        + Certificates.subject(leaf) + ": the signing key does not belong to it");
            }
            if (level.atLeast(Level.B_T)) {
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

    // ── B-LT: document security store ──────────────────────────────────────────────────────────────────────────────

    /** Certificates (DER) and revocation lists (DER) a validator needs for the chains of the signer and the TSA. */
    record ValidationData(List<byte[]> certificates, List<byte[]> crls) {
    }

    /**
     * Adds a document security store (/DSS) in an incremental update: every certificate of the signature and its
     * timestamp, and a current revocation list for each one that is not a self-signed root. A revoked certificate, or
     * one whose revocation status cannot be fetched, stops the document.
     */
    private byte[] withValidationData(byte[] pdf) {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDSignature signature = document.getLastSignatureDictionary();
            CMSSignedData cms = cmsOf(signature.getContents(pdf));
            List<X509Certificate> pool = new ArrayList<>(certificates(cms.getCertificates()));
            SignerInformation signer = cms.getSignerInfos().getSigners().iterator().next();
            Attribute stamp = signer.getUnsignedAttributes() == null ? null
                    : signer.getUnsignedAttributes().get(PKCSObjectIdentifiers.id_aa_signatureTimeStampToken);
            if (stamp != null) {
                TimeStampToken token = new TimeStampToken(new CMSSignedData(
                        stamp.getAttrValues().getObjectAt(0).toASN1Primitive().getEncoded()));
                pool.addAll(certificates(token.getCertificates()));
            }
            pool.addAll(tsa.trust());
            ValidationData data = validationData(pool);
            COSDictionary catalog = document.getDocumentCatalog().getCOSObject();
            COSDictionary dss = new COSDictionary();
            dss.setItem(CERTS, streams(document, data.certificates()));
            if (!data.crls().isEmpty()) {
                dss.setItem(CRLS, streams(document, data.crls()));
            }
            dss.setNeedToBeUpdated(true);
            catalog.setItem(DSS, dss);
            catalog.setNeedToBeUpdated(true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.saveIncremental(out);
            return out.toByteArray();
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("The validation data cannot be added to the PDF: " + e.getMessage(), e);
        }
    }

    /** The certificates of {@code pool} without duplicates, and a checked revocation list for each non-root one. */
    ValidationData validationData(List<X509Certificate> pool) {
        Map<ByteBuffer, X509Certificate> unique = new LinkedHashMap<>();
        for (X509Certificate certificate : pool) {
            try {
                unique.putIfAbsent(ByteBuffer.wrap(certificate.getEncoded()), certificate);
            } catch (GeneralSecurityException e) {
                throw new CryptoException("A certificate cannot be encoded", e);
            }
        }
        List<X509Certificate> all = List.copyOf(unique.values());
        Map<String, byte[]> lists = new LinkedHashMap<>();
        for (X509Certificate certificate : all) {
            if (Certificates.selfSigned(certificate)) {
                continue;
            }
            X509Certificate issuer = all.stream()
                    .filter(candidate -> candidate.getSubjectX500Principal().equals(certificate.getIssuerX500Principal()))
                    .filter(candidate -> {
                        try {
                            certificate.verify(candidate.getPublicKey());
                            return true;
                        } catch (GeneralSecurityException e) {
                            return false;
                        }
                    })
                    .findFirst()
                    .orElseThrow(() -> new CryptoException("The issuer of " + Certificates.subject(certificate)
                            + " is not among the certificates of the signature and its timestamp, so its revocation "
                            + "status cannot be checked"));
            CrlSource.Crl crl = crls.notRevoked(certificate, issuer);
            lists.putIfAbsent(crl.url(), crl.encoded());
        }
        List<byte[]> certificates = new ArrayList<>(unique.keySet().stream().map(ByteBuffer::array).toList());
        return new ValidationData(certificates, List.copyOf(lists.values()));
    }

    private static COSArray streams(PDDocument document, List<byte[]> items) throws IOException {
        COSArray array = new COSArray();
        for (byte[] item : items) {
            COSStream stream = document.getDocument().createCOSStream();
            try (OutputStream out = stream.createOutputStream()) {
                out.write(item);
            }
            stream.setNeedToBeUpdated(true);
            array.add(stream);
        }
        array.setNeedToBeUpdated(true);
        return array;
    }

    /** The CMS in a signature's /Contents, which is zero-padded to its reserved size: the first ASN.1 object only. */
    static CMSSignedData cmsOf(byte[] contents) throws Exception {
        try (ASN1InputStream in = new ASN1InputStream(contents)) {
            return new CMSSignedData(ContentInfo.getInstance(in.readObject()));
        }
    }

    private static List<X509Certificate> certificates(Store<X509CertificateHolder> store) throws GeneralSecurityException {
        JcaX509CertificateConverter converter = new JcaX509CertificateConverter();
        List<X509Certificate> certificates = new ArrayList<>();
        for (X509CertificateHolder holder : store.getMatches(null)) {
            certificates.add(converter.getCertificate(holder));
        }
        return certificates;
    }

    // ── B-LTA: document timestamp ──────────────────────────────────────────────────────────────────────────────────

    /** A document timestamp (/Type /DocTimeStamp, SubFilter ETSI.RFC3161) over the whole file, DSS included. */
    private byte[] withDocumentTimestamp(byte[] pdf) {
        try (PDDocument document = Loader.loadPDF(pdf); SignatureOptions options = new SignatureOptions()) {
            PDSignature stamp = new PDSignature();
            stamp.setType(COSName.DOC_TIME_STAMP);
            stamp.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            stamp.setSubFilter(ETSI_RFC3161);
            options.setPreferredSignatureSize(properties.getSignatureSize());
            document.addSignature(stamp, content -> tsa.timestamp(content.readAllBytes()), options);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.saveIncremental(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("The document timestamp cannot be added: " + e.getMessage(), e);
        }
    }

    Optional<Material> current() {
        return Optional.ofNullable(resolve().material());
    }
}
