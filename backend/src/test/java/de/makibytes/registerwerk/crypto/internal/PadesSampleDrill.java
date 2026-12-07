package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Writes signed sample PDFs for an independent validator (EU DSS, {@code scripts/pades-validation-drill.sh}): each
 * algorithm at PAdES-B-B and -B-T, B-LT and B-LTA with the revocation lists in the file (the validator trusts only the
 * root there and fetches nothing), and one document changed after signing. Only runs when
 * {@code registerwerk.pades.samples} names the output directory. (Ed25519 is not among them: DSS's default rules do
 * not authorise EdDSA for signature creation, which is why the signer refuses it.)
 */
@EnabledIfSystemProperty(named = "registerwerk.pades.samples", matches = ".+")
@DisplayName("PAdES samples for the independent validator")
class PadesSampleDrill {

    static final String MARKER = "Registerauszug Testdokument";

    static byte[] document() throws Exception {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            // Uncompressed, so the drill can change one letter after signing without breaking the file.
            try (PDPageContentStream text = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, false)) {
                text.beginText();
                text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
                text.newLineAtOffset(72, 700);
                text.showText(MARKER);
                text.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void writeSamples() throws Exception {
        Path out = Path.of(System.getProperty("registerwerk.pades.samples"));
        Files.createDirectories(out);
        Map<String, String> expected = new LinkedHashMap<>();
        List<X509Certificate> trusted = new ArrayList<>();
        TestPki pki = new TestPki(null);
        try (TestTsa tsa = new TestTsa(pki)) {
            trusted.add(tsa.tsa.certificate());
            for (AlgorithmId algorithm : List.of(AlgorithmId.RSA_PKCS1_SHA256, AlgorithmId.ECDSA_P256,
                    AlgorithmId.ECDSA_P384)) {
                TestPki.Issued issued = pki.signer(algorithm);
                trusted.add(issued.certificate());
                Path keystore = pki.pkcs12(issued, Files.createTempFile("docsig", ".p12"), "changeit");
                for (boolean timestamp : List.of(false, true)) {
                    DocumentSigningProperties properties = new DocumentSigningProperties();
                    properties.setKeystorePath(keystore.toString());
                    properties.setKeystorePassword("changeit");
                    properties.setKeyAlias("docsig");
                    if (timestamp) {
                        properties.setTsaUrl(tsa.url());
                    }
                    PadesDocumentSigner signer = signer(properties);
                    String name = algorithm.id() + (timestamp ? "-t" : "-b") + ".pdf";
                    byte[] pdf = signer.signPdf(document(), "Registerauszug");
                    Files.write(out.resolve(name), pdf);
                    expected.put(name, timestamp ? "PAdES_BASELINE_T" : "PAdES_BASELINE_B");
                    if (algorithm == AlgorithmId.ECDSA_P384 && timestamp) {
                        Files.write(out.resolve("tampered.pdf"), tamper(pdf));
                        expected.put("tampered.pdf", "TOTAL_FAILED");
                    }
                }
            }
        }
        // B-LT and B-LTA: certificates that name their CRL; the validator trusts only the root and must find the rest
        // (certificates and the CRL) in the file, since the test CA is gone by then.
        TestPki longTermPki = new TestPki(null);
        try (TestTsa tsa = new TestTsa(longTermPki, true)) {
            for (AlgorithmId algorithm : List.of(AlgorithmId.ECDSA_P384, AlgorithmId.RSA_PKCS1_SHA256)) {
                TestPki.Issued issued = longTermPki.signer(algorithm);
                tsa.crl = longTermPki.crl().getEncoded();
                Path keystore = longTermPki.pkcs12(issued, Files.createTempFile("docsig", ".p12"), "changeit");
                for (String level : List.of("B-T", "B-LT", "B-LTA")) {
                    DocumentSigningProperties properties = new DocumentSigningProperties();
                    properties.setKeystorePath(keystore.toString());
                    properties.setKeystorePassword("changeit");
                    properties.setKeyAlias("docsig");
                    properties.setTsaUrl(tsa.url());
                    properties.setLevel(level);
                    String name = algorithm.id() + "-" + level.substring(2).toLowerCase() + "-root-trust.pdf";
                    Files.write(out.resolve(name), signer(properties).signPdf(document(), "Registerauszug"));
                    TestPki.pem(out.resolve(name + ".trusted.pem"), longTermPki.root);
                    // Control: without the revocation data in the file, the same CA cannot be validated offline.
                    expected.put(name, level.equals("B-T") ? "INDETERMINATE" : "PAdES_BASELINE_" + level.substring(2));
                }
            }
        }
        TestPki.pem(out.resolve("trusted.pem"), trusted.toArray(X509Certificate[]::new));
        StringBuilder properties = new StringBuilder();
        expected.forEach((file, level) -> properties.append(file).append('=').append(level).append('\n'));
        Files.writeString(out.resolve("expected.properties"), properties);
        assertThat(expected).hasSize(13);
    }

    private static PadesDocumentSigner signer(DocumentSigningProperties properties) {
        return new PadesDocumentSigner(properties, mock(KeyRegistry.class), mock(CryptoKeyRepository.class),
                new ConfiguredCryptoPolicy(new CryptoProperties()), new MockEnvironment(), new SimpleMeterRegistry());
    }

    /** The same document with one letter of the signed text changed: same length, same structure, wrong digest. */
    static byte[] tamper(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int at = text.indexOf("(" + MARKER + ")");
        assertThat(at).isPositive();
        byte[] copy = pdf.clone();
        copy[at + 1] = (byte) 'r';
        return copy;
    }
}
