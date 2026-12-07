package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.bouncycastle.asn1.ASN1InputStream;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.ess.SigningCertificateV2;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.tsp.TimeStampToken;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real PDFs signed and taken apart again: what a validator looks at, checked here with PDFBox and Bouncy Castle. */
@DisplayName("PAdES document signatures")
class PadesDocumentSignerTest {

    @TempDir
    Path dir;

    private final KeyRegistry registry = mock(KeyRegistry.class);
    private final CryptoKeyRepository keys = mock(CryptoKeyRepository.class);

    static byte[] blankPdf() throws Exception {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private PadesDocumentSigner signer(DocumentSigningProperties properties, CryptoProperties crypto, boolean production) {
        return new PadesDocumentSigner(properties, registry, keys, new ConfiguredCryptoPolicy(crypto),
                new MockEnvironment().withProperty("REGISTERWERK_PRODUCTION_MODE", String.valueOf(production)),
                new SimpleMeterRegistry());
    }

    private PadesDocumentSigner signer(DocumentSigningProperties properties) {
        return signer(properties, new CryptoProperties(), false);
    }

    private DocumentSigningProperties keystore(TestPki pki, TestPki.Issued issued) throws Exception {
        DocumentSigningProperties properties = new DocumentSigningProperties();
        properties.setKeystorePath(pki.pkcs12(issued, dir.resolve("docsig-" + System.nanoTime() + ".p12"), "changeit").toString());
        properties.setKeystorePassword("changeit");
        properties.setKeyAlias("docsig");
        return properties;
    }

    /** The signature dictionary and the CMS behind it, as a validator reads them. */
    record Extracted(PDSignature dictionary, CMSSignedData cms, SignerInformation signer, long length) {
    }

    /** The document's (first) CAdES signature; a B-LTA file has a document timestamp after it. */
    static Extracted extract(byte[] pdf) throws Exception {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDSignature dictionary = document.getSignatureDictionaries().stream()
                    .filter(s -> "ETSI.CAdES.detached".equals(s.getSubFilter())).findFirst().orElseThrow();
            // The /Contents string is zero-padded to its reserved size; a validator reads the first ASN.1 object.
            ContentInfo contentInfo;
            try (ASN1InputStream in = new ASN1InputStream(dictionary.getContents(pdf))) {
                contentInfo = ContentInfo.getInstance(in.readObject());
            }
            CMSSignedData cms = new CMSSignedData(new CMSProcessableByteArray(dictionary.getSignedContent(pdf)), contentInfo);
            return new Extracted(dictionary, cms, cms.getSignerInfos().getSigners().iterator().next(), pdf.length);
        }
    }

    @ParameterizedTest
    @EnumSource(value = AlgorithmId.class, names = {"RSA_PKCS1_SHA256", "ECDSA_P256", "ECDSA_P384"})
    @DisplayName("each algorithm: ETSI.CAdES.detached, verifies, signing-certificate-v2 present, signing-time absent")
    void padesBaselineB(AlgorithmId algorithm) throws Exception {
        TestPki pki = new TestPki(null);
        TestPki.Issued issued = pki.signer(algorithm);
        PadesDocumentSigner signer = signer(keystore(pki, issued));

        byte[] pdf = signer.signPdf(blankPdf(), "Registerauszug");
        Extracted extracted = extract(pdf);

        assertThat(signer.claim()).startsWith("PAdES-B-B, ");
        assertThat(extracted.dictionary().getSubFilter()).isEqualTo("ETSI.CAdES.detached");
        assertThat(extracted.dictionary().getSignDate()).isNotNull();
        int[] range = extracted.dictionary().getByteRange();
        assertThat(range[0]).isZero();
        assertThat((long) range[2] + range[3]).as("the signature covers the whole file").isEqualTo(extracted.length());
        assertThat(extracted.signer().verify(new JcaSimpleSignerInfoVerifierBuilder().build(issued.certificate()))).isTrue();
        assertThat(extracted.signer().getSignedAttributes().get(CMSAttributes.signingTime)).isNull();
        Attribute essV2 = extracted.signer().getSignedAttributes().get(PKCSObjectIdentifiers.id_aa_signingCertificateV2);
        byte[] certHash = SigningCertificateV2.getInstance(essV2.getAttrValues().getObjectAt(0)).getCerts()[0].getCertHash();
        assertThat(certHash).isEqualTo(MessageDigest.getInstance("SHA-256").digest(issued.certificate().getEncoded()));
        assertThat(extracted.cms().getCertificates().getMatches(null)).hasSize(2);
        ASN1ObjectIdentifier digest = new ASN1ObjectIdentifier(extracted.signer().getDigestAlgOID());
        assertThat(digest).isEqualTo(switch (algorithm) {
            case ECDSA_P384 -> NISTObjectIdentifiers.id_sha384;
            default -> NISTObjectIdentifiers.id_sha256;
        });
    }

    @Test
    @DisplayName("with a TSA: a signature timestamp over the signature value, from a timestamping certificate (B-T)")
    void padesBaselineT() throws Exception {
        TestPki pki = new TestPki(null);
        TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P384);
        try (TestTsa tsa = new TestTsa(pki)) {
            DocumentSigningProperties properties = keystore(pki, issued);
            properties.setTsaUrl(tsa.url());
            properties.setTsaTrust(TestPki.pem(dir.resolve("tsa-trust.pem"), pki.root).toString());
            PadesDocumentSigner signer = signer(properties);

            Extracted extracted = extract(signer.signPdf(blankPdf(), "Registerauszug"));

            assertThat(signer.claim()).isEqualTo("PAdES-B-T, ECDSA P-384");
            Attribute stamp = extracted.signer().getUnsignedAttributes().get(PKCSObjectIdentifiers.id_aa_signatureTimeStampToken);
            TimeStampToken token = new TimeStampToken(new CMSSignedData(stamp.getAttrValues().getObjectAt(0).toASN1Primitive().getEncoded()));
            assertThat(token.getTimeStampInfo().getMessageImprintDigest())
                    .isEqualTo(MessageDigest.getInstance("SHA-256").digest(extracted.signer().getSignature()));
            token.validate(new JcaSimpleSignerInfoVerifierBuilder().build(tsa.tsa.certificate()));
            assertThat(extracted.signer().verify(new JcaSimpleSignerInfoVerifierBuilder().build(issued.certificate()))).isTrue();
        }
    }

    @Test
    @DisplayName("a TSA that fails, answers for other data or is not trusted: no document, never a quietly weaker one")
    void timestampFailuresRefuse() throws Exception {
        TestPki pki = new TestPki(null);
        TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P256);
        try (TestTsa tsa = new TestTsa(pki)) {
            DocumentSigningProperties properties = keystore(pki, issued);
            properties.setTsaUrl(tsa.url());
            PadesDocumentSigner signer = signer(properties);

            tsa.mode = TestTsa.Mode.HTTP_500;
            assertThatThrownBy(() -> signer.signPdf(blankPdf(), "x")).hasMessageContaining("answered HTTP 500");
            assertThat(tsa.requests.get()).as("one retry").isEqualTo(2);
            tsa.mode = TestTsa.Mode.WRONG_IMPRINT;
            assertThatThrownBy(() -> signer.signPdf(blankPdf(), "x")).hasMessageContaining("not acceptable");
            tsa.mode = TestTsa.Mode.REJECT;
            assertThatThrownBy(() -> signer.signPdf(blankPdf(), "x")).hasMessageContaining("refused the request");

            tsa.mode = TestTsa.Mode.OK;
            TestPki other = new TestPki(null);
            properties.setTsaTrust(TestPki.pem(dir.resolve("other.pem"), other.root).toString());
            PadesDocumentSigner untrusting = signer(properties);
            assertThatThrownBy(() -> untrusting.signPdf(blankPdf(), "x")).hasMessageContaining("does not chain");
        }
    }

    private CryptoKey registryRow(TestPki.Issued issued, X509Certificate... chain) {
        CryptoKey row = new CryptoKey("doc-key", CryptoPurpose.DOCUMENT_SIGNATURE, AlgorithmId.ECDSA_P384, "PKCS11",
                "pkcs11:object=doc", issued.keys().getPublic().getEncoded(), "sha256:00", null);
        if (chain.length > 0) {
            row.attachCertificate(Certificates.pem(List.of(chain)), Instant.now());
        }
        return row;
    }

    @Test
    @DisplayName("key in the registry: its attached certificate names the signer; a key of another certificate never signs")
    void registryKey() throws Exception {
        TestPki pki = new TestPki(null);
        TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P384);
        DocumentSigningProperties properties = new DocumentSigningProperties();
        when(registry.activeSigningKey(eq(CryptoPurpose.DOCUMENT_SIGNATURE), eq(AlgorithmId.ECDSA_P384)))
                .thenReturn(Optional.of(key(issued.keys().getPrivate())));
        when(keys.findByKid("doc-key")).thenReturn(Optional.of(registryRow(issued)));
        PadesDocumentSigner signer = signer(properties);

        assertThat(signer.usable()).singleElement().asString().contains("doc-key has no certificate");
        assertThatThrownBy(() -> signer.check(true)).hasMessageContaining("has no certificate");

        when(keys.findByKid("doc-key")).thenReturn(Optional.of(registryRow(issued, issued.certificate(), pki.root)));
        assertThat(signer.isConfigured()).isTrue();
        assertThat(signer.current()).get().extracting(PadesDocumentSigner.Material::custody).asString()
                .contains("key doc-key (PKCS11)");
        assertThatCode(() -> signer.check(true)).doesNotThrowAnyException();
        Extracted extracted = extract(signer.signPdf(blankPdf(), "Registerauszug"));
        assertThat(extracted.signer().verify(new JcaSimpleSignerInfoVerifierBuilder().build(issued.certificate()))).isTrue();

        KeyPair stranger = LocalKeys.generate(AlgorithmId.ECDSA_P384);
        when(registry.activeSigningKey(any(), any())).thenReturn(Optional.of(key(stranger.getPrivate())));
        assertThatThrownBy(() -> signer.signPdf(blankPdf(), "x")).hasMessageContaining("does not belong");
        assertThatThrownBy(() -> signer.check(true)).hasMessageContaining("does not belong");

        when(registry.activeSigningKey(any(), any())).thenReturn(Optional.empty());
        assertThat(signer.isConfigured()).isFalse();
        assertThat(signer.usable()).singleElement().asString().contains("ACTIVE document-signature ecdsa-p384 key");

        // The policy decides which registry key signs: with RSA produced, the P-384 key is not used.
        CryptoProperties rsa = new CryptoProperties();
        CryptoProperties.Purpose purpose = new CryptoProperties.Purpose();
        purpose.setProduce("rsa-pkcs1-sha256");
        rsa.getPurposes().put("document-signature", purpose);
        when(registry.activeSigningKey(eq(CryptoPurpose.DOCUMENT_SIGNATURE), eq(AlgorithmId.ECDSA_P384)))
                .thenReturn(Optional.of(key(issued.keys().getPrivate())));
        assertThat(signer(properties, rsa, false).usable()).singleElement().asString()
                .contains("ACTIVE document-signature rsa-pkcs1-sha256 key");
    }

    private static SigningKey key(PrivateKey key) {
        return new SigningKey() {
            @Override public String kid() { return "doc-key"; }
            @Override public AlgorithmId algorithm() { return AlgorithmId.ECDSA_P384; }
            @Override public byte[] sign(byte[] message) {
                try {
                    Signature signature = Signature.getInstance("SHA384withECDSA");
                    signature.initSign(key);
                    signature.update(message);
                    return signature.sign();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }

    @Test
    @DisplayName("floors: RSA below 3072 bits in production, an expired certificate, a key not for signing, a policy that refuses")
    void floors() throws Exception {
        TestPki pki = new TestPki(null);
        TestPki.Issued rsa2048 = pki.issue("CN=old", TestPki.rsa(2048), Instant.now().minus(Duration.ofDays(1)),
                Instant.now().plus(Duration.ofDays(30)), new KeyUsage(KeyUsage.digitalSignature), null);
        assertThat(signer(keystore(pki, rsa2048)).isConfigured()).as("outside production still usable").isTrue();
        assertThatThrownBy(() -> signer(keystore(pki, rsa2048), new CryptoProperties(), true).check(true))
                .hasMessageContaining("at least 3072 bits");

        TestPki.Issued expired = pki.issue("CN=expired", LocalKeys.generate(AlgorithmId.ECDSA_P256),
                Instant.now().minus(Duration.ofDays(60)), Instant.now().minus(Duration.ofDays(1)),
                new KeyUsage(KeyUsage.digitalSignature), null);
        PadesDocumentSigner expiredSigner = signer(keystore(pki, expired));
        assertThat(expiredSigner.isConfigured()).isFalse();
        assertThatThrownBy(() -> expiredSigner.signPdf(blankPdf(), "x")).hasMessageContaining("not valid now");

        TestPki.Issued caKey = pki.issue("CN=wrong usage", LocalKeys.generate(AlgorithmId.ECDSA_P256),
                Instant.now().minus(Duration.ofDays(1)), Instant.now().plus(Duration.ofDays(30)),
                new KeyUsage(KeyUsage.keyCertSign), null);
        assertThat(signer(keystore(pki, caKey)).usable()).singleElement().asString().contains("key usage");

        CryptoProperties onlyP384 = new CryptoProperties();
        CryptoProperties.Purpose purpose = new CryptoProperties.Purpose();
        purpose.setProduce("ecdsa-p384");
        purpose.setAccept(List.of("ecdsa-p384"));
        onlyP384.getPurposes().put("document-signature", purpose);
        assertThat(signer(keystore(pki, pki.signer(AlgorithmId.ECDSA_P256)), onlyP384, false).usable())
                .singleElement().asString().contains("does not accept ecdsa-p256");

        CryptoProperties broken = new CryptoProperties();
        broken.getAlgorithmStates().put("ecdsa-p256", "broken");
        assertThat(signer(keystore(pki, pki.signer(AlgorithmId.ECDSA_P256)), broken, false).usable())
                .anySatisfy(p -> assertThat(p).contains("marked BROKEN"));
    }

    @Test
    @DisplayName("nothing configured: unsigned with an empty claim; production refuses unless unsigned output is acknowledged")
    void unconfigured() throws Exception {
        DocumentSigningProperties none = new DocumentSigningProperties();
        PadesDocumentSigner signer = signer(none);

        assertThat(signer.isConfigured()).isFalse();
        assertThat(signer.claim()).isEmpty();
        assertThatCode(() -> signer.check(false)).doesNotThrowAnyException();
        assertThatThrownBy(() -> signer(none, new CryptoProperties(), true).check(true)).hasMessageContaining("allow-unsigned");
        none.setAllowUnsigned(true);
        assertThatCode(() -> signer(none, new CryptoProperties(), true).check(true)).doesNotThrowAnyException();

        DocumentSigningProperties missing = new DocumentSigningProperties();
        missing.setKeystorePath(dir.resolve("missing.p12").toString());
        assertThatThrownBy(() -> signer(missing, new CryptoProperties(), true).check(true)).hasMessageContaining("cannot be read");
    }

    @Test
    @DisplayName("algorithms follow the certificate's key; other keys are refused")
    void algorithmOfCertificate() throws Exception {
        TestPki pki = new TestPki(null);
        for (AlgorithmId algorithm : List.of(AlgorithmId.RSA_PKCS1_SHA256, AlgorithmId.ECDSA_P256, AlgorithmId.ECDSA_P384)) {
            assertThat(PadesDocumentSigner.algorithmOf(pki.signer(algorithm).certificate())).isEqualTo(algorithm);
        }
        X509Certificate ed25519 = pki.signer(AlgorithmId.ED25519).certificate();
        assertThatThrownBy(() -> PadesDocumentSigner.algorithmOf(ed25519)).hasMessageContaining("do not authorise EdDSA");
        X509Certificate mlDsa = pki.issue("CN=pq", LocalKeys.generate(AlgorithmId.ML_DSA_65), Instant.now(),
                Instant.now().plus(Duration.ofDays(1)), new KeyUsage(KeyUsage.digitalSignature), null).certificate();
        assertThatThrownBy(() -> PadesDocumentSigner.algorithmOf(mlDsa)).hasMessageContaining("do not use");
        X509Certificate rsa1024 = pki.issue("CN=weak", TestPki.rsa(1024), Instant.now(),
                Instant.now().plus(Duration.ofDays(1)), new KeyUsage(KeyUsage.digitalSignature), null).certificate();
        assertThatThrownBy(() -> PadesDocumentSigner.algorithmOf(rsa1024)).hasMessageContaining("1024-bit");
    }

    // ── B-LT and B-LTA ───────────────────────────────────────────────────────────────────────────────────────────

    /** A PKI whose certificates name the CRL the test TSA's server publishes, and a signer issued under it. */
    private record LongTerm(TestPki pki, TestTsa tsa, TestPki.Issued issued) implements AutoCloseable {
        static LongTerm start() throws Exception {
            TestPki pki = new TestPki(null);
            TestTsa tsa = new TestTsa(pki, true);
            TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P384);
            tsa.crl = pki.crl().getEncoded();
            return new LongTerm(pki, tsa, issued);
        }

        @Override
        public void close() {
            tsa.close();
        }
    }

    private DocumentSigningProperties longTerm(LongTerm setup, String level) throws Exception {
        DocumentSigningProperties properties = keystore(setup.pki(), setup.issued());
        properties.setTsaUrl(setup.tsa().url());
        properties.setLevel(level);
        return properties;
    }

    private static COSDictionary dss(PDDocument document) {
        return document.getDocumentCatalog().getCOSObject().getCOSDictionary(COSName.getPDFName("DSS"));
    }

    private static byte[] bytes(COSArray array, int index) throws Exception {
        try (var in = ((COSStream) array.getObject(index)).createInputStream()) {
            return in.readAllBytes();
        }
    }

    @Test
    @DisplayName("B-LT: a document security store after the signature, with every certificate and the checked CRL")
    void padesBaselineLt() throws Exception {
        try (LongTerm setup = LongTerm.start()) {
            PadesDocumentSigner signer = signer(longTerm(setup, "B-LT"));
            byte[] pdf = signer.signPdf(blankPdf(), "Registerauszug");

            assertThat(signer.claim()).isEqualTo("PAdES-B-LT, ECDSA P-384");
            try (PDDocument document = Loader.loadPDF(pdf)) {
                COSDictionary dss = dss(document);
                assertThat(dss).as("/DSS in the catalog").isNotNull();
                COSArray certs = dss.getCOSArray(COSName.getPDFName("Certs"));
                COSArray crls = dss.getCOSArray(COSName.getPDFName("CRLs"));
                assertThat(certs.size()).as("signer, root, TSA").isEqualTo(3);
                assertThat(crls.size()).as("one CRL serves the signer and the TSA").isEqualTo(1);
                assertThat(bytes(crls, 0)).isEqualTo(setup.tsa().crl);
            }
            Extracted extracted = extract(pdf);
            assertThat(extracted.signer().verify(new JcaSimpleSignerInfoVerifierBuilder().build(setup.issued().certificate())))
                    .isTrue();
            int[] range = extracted.dictionary().getByteRange();
            assertThat((long) range[2] + range[3]).as("the DSS is an incremental update after the signature")
                    .isLessThan(pdf.length);
            assertThat(extracted.signer().getUnsignedAttributes().get(PKCSObjectIdentifiers.id_aa_signatureTimeStampToken))
                    .isNotNull();
            assertThat(setup.tsa().crlRequests.get()).as("fetched once, then reused").isEqualTo(1);
        }
    }

    @Test
    @DisplayName("B-LTA: a document timestamp (ETSI.RFC3161) over the whole file, DSS included")
    void padesBaselineLta() throws Exception {
        try (LongTerm setup = LongTerm.start()) {
            PadesDocumentSigner signer = signer(longTerm(setup, "b-lta"));
            byte[] pdf = signer.signPdf(blankPdf(), "Registerauszug");

            assertThat(signer.claim()).isEqualTo("PAdES-B-LTA, ECDSA P-384");
            try (PDDocument document = Loader.loadPDF(pdf)) {
                assertThat(document.getSignatureDictionaries()).hasSize(2);
                assertThat(dss(document)).isNotNull();
                PDSignature stamp = document.getLastSignatureDictionary();
                assertThat(stamp.getCOSObject().getNameAsString(COSName.TYPE)).isEqualTo("DocTimeStamp");
                assertThat(stamp.getSubFilter()).isEqualTo("ETSI.RFC3161");
                int[] range = stamp.getByteRange();
                assertThat((long) range[2] + range[3]).as("covers the whole file").isEqualTo(pdf.length);
                TimeStampToken token = new TimeStampToken(PadesDocumentSigner.cmsOf(stamp.getContents(pdf)));
                assertThat(token.getTimeStampInfo().getMessageImprintDigest())
                        .isEqualTo(MessageDigest.getInstance("SHA-256").digest(stamp.getSignedContent(pdf)));
                token.validate(new JcaSimpleSignerInfoVerifierBuilder().build(setup.tsa().tsa.certificate()));
            }
            assertThat(extract(pdf).signer().verify(new JcaSimpleSignerInfoVerifierBuilder()
                    .build(setup.issued().certificate()))).isTrue();
        }
    }

    @Test
    @DisplayName("B-LT refuses a revoked signer, an unreachable CRL and a certificate without one; start-up checks the CRLs")
    void longTermRefusals() throws Exception {
        try (LongTerm setup = LongTerm.start()) {
            PadesDocumentSigner signer = signer(longTerm(setup, "B-LT"));

            setup.tsa().crl = setup.pki().crl(setup.issued().certificate()).getEncoded();
            assertThatThrownBy(() -> signer.signPdf(blankPdf(), "x")).hasMessageContaining("is revoked");

            setup.tsa().crl = null;
            PadesDocumentSigner fresh = signer(longTerm(setup, "B-LT"));
            assertThatThrownBy(() -> fresh.signPdf(blankPdf(), "x")).hasMessageContaining("No usable revocation list")
                    .hasMessageContaining("HTTP 404");
            assertThatThrownBy(() -> fresh.check(true)).hasMessageContaining("No usable revocation list");
        }
        TestPki pki = new TestPki(null);
        TestPki.Issued withoutCrl = pki.signer(AlgorithmId.ECDSA_P384);
        try (TestTsa tsa = new TestTsa(pki, true)) {
            tsa.crl = pki.crl().getEncoded();
            DocumentSigningProperties properties = keystore(pki, withoutCrl);
            properties.setTsaUrl(tsa.url());
            properties.setLevel("B-LT");
            assertThatThrownBy(() -> signer(properties).signPdf(blankPdf(), "x"))
                    .hasMessageContaining("names no HTTP CRL distribution point");
        }
    }

    @Test
    @DisplayName("levels: blank follows the TSA, B-T and above need one, a typo stops start-up")
    void levels() {
        assertThat(PadesDocumentSigner.Level.of("", false)).isEqualTo(PadesDocumentSigner.Level.B_B);
        assertThat(PadesDocumentSigner.Level.of(" ", true)).isEqualTo(PadesDocumentSigner.Level.B_T);
        assertThat(PadesDocumentSigner.Level.of("PAdES-B-LT", true)).isEqualTo(PadesDocumentSigner.Level.B_LT);
        assertThat(PadesDocumentSigner.Level.of("b-b", true)).isEqualTo(PadesDocumentSigner.Level.B_B);
        assertThatThrownBy(() -> PadesDocumentSigner.Level.of("B-LTA", false)).hasMessageContaining("tsa-url");
        assertThatThrownBy(() -> PadesDocumentSigner.Level.of("B-X", true)).hasMessageContaining("B-B, B-T, B-LT or B-LTA");
        DocumentSigningProperties properties = new DocumentSigningProperties();
        properties.setLevel("B-T");
        assertThatThrownBy(() -> signer(properties)).hasMessageContaining("needs a timestamp authority");
    }
}
