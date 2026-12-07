package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.pdfbox.Loader;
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

    static byte[] blankPdf() throws Exception {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private PadesDocumentSigner signer(DocumentSigningProperties properties, CryptoProperties crypto, boolean production) {
        return new PadesDocumentSigner(properties, registry, new ConfiguredCryptoPolicy(crypto),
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

    static Extracted extract(byte[] pdf) throws Exception {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDSignature dictionary = document.getLastSignatureDictionary();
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

    @Test
    @DisplayName("key in the registry: the chain is configured, the active key signs; a key of another certificate never does")
    void registryKey() throws Exception {
        TestPki pki = new TestPki(null);
        TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P384);
        DocumentSigningProperties properties = new DocumentSigningProperties();
        properties.setCertificateChain(TestPki.pem(dir.resolve("chain.pem"), issued.certificate(), pki.root).toString());
        when(registry.activeSigningKey(eq(CryptoPurpose.DOCUMENT_SIGNATURE), eq(AlgorithmId.ECDSA_P384)))
                .thenReturn(Optional.of(key(issued.keys().getPrivate())));
        PadesDocumentSigner signer = signer(properties);

        assertThat(signer.isConfigured()).isTrue();
        assertThatCode(() -> signer.check(true)).doesNotThrowAnyException();
        Extracted extracted = extract(signer.signPdf(blankPdf(), "Registerauszug"));
        assertThat(extracted.signer().verify(new JcaSimpleSignerInfoVerifierBuilder().build(issued.certificate()))).isTrue();

        KeyPair stranger = LocalKeys.generate(AlgorithmId.ECDSA_P384);
        when(registry.activeSigningKey(any(), any())).thenReturn(Optional.of(key(stranger.getPrivate())));
        assertThatThrownBy(() -> signer.signPdf(blankPdf(), "x")).hasMessageContaining("does not belong");
        assertThatThrownBy(() -> signer.check(true)).hasMessageContaining("does not belong");

        when(registry.activeSigningKey(any(), any())).thenReturn(Optional.empty());
        assertThat(signer.isConfigured()).isFalse();
        assertThat(signer.usable()).singleElement().asString().contains("no ACTIVE document-signature ecdsa-p384 key");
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

        TestPki pki = new TestPki(null);
        DocumentSigningProperties both = keystore(pki, pki.signer(AlgorithmId.ECDSA_P256));
        both.setCertificateChain(TestPki.pem(dir.resolve("x.pem"), pki.root).toString());
        assertThatThrownBy(() -> signer(both, new CryptoProperties(), true).check(true)).hasMessageContaining("not both");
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
}
