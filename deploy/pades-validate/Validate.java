import eu.europa.esig.dss.enumerations.Indication;
import eu.europa.esig.dss.enumerations.SignatureLevel;
import eu.europa.esig.dss.model.FileDocument;
import eu.europa.esig.dss.model.x509.CertificateToken;
import eu.europa.esig.dss.simplereport.SimpleReport;
import eu.europa.esig.dss.spi.validation.CommonCertificateVerifier;
import eu.europa.esig.dss.spi.x509.CommonTrustedCertificateSource;
import eu.europa.esig.dss.validation.SignedDocumentValidator;
import eu.europa.esig.dss.validation.reports.Reports;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Validates every PDF listed in expected.properties with EU DSS and compares the result: a PAdES level means "this
 * format, and TOTAL_PASSED"; TOTAL_FAILED means the validator must reject the signature. Exit code 1 on any difference.
 */
public class Validate {

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Properties expected = new Properties();
        try (InputStream in = new FileInputStream(dir.resolve("expected.properties").toFile())) {
            expected.load(in);
        }
        CommonTrustedCertificateSource trusted = new CommonTrustedCertificateSource();
        try (InputStream in = Files.newInputStream(dir.resolve("trusted.pem"))) {
            for (Certificate certificate : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                trusted.addCertificate(new CertificateToken((X509Certificate) certificate));
            }
        }
        int failures = 0;
        Map<String, String> sorted = new TreeMap<>();
        expected.forEach((k, v) -> sorted.put((String) k, (String) v));
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            CommonCertificateVerifier verifier = new CommonCertificateVerifier();
            verifier.setTrustedCertSources(trusted);
            verifier.setAIASource(null);
            verifier.setOcspSource(null);
            verifier.setCrlSource(null);
            SignedDocumentValidator validator = SignedDocumentValidator.fromDocument(new FileDocument(dir.resolve(entry.getKey()).toFile()));
            validator.setCertificateVerifier(verifier);
            Reports reports = validator.validateDocument();
            SimpleReport report = reports.getSimpleReport();
            List<String> ids = report.getSignatureIdList();
            String outcome;
            boolean ok;
            if (ids.size() != 1) {
                outcome = ids.size() + " signatures";
                ok = false;
            } else {
                String id = ids.getFirst();
                SignatureLevel level = report.getSignatureFormat(id);
                Indication indication = report.getIndication(id);
                outcome = level + " " + indication + (report.getSubIndication(id) != null ? "/" + report.getSubIndication(id) : "");
                ok = entry.getValue().equals("TOTAL_FAILED")
                        ? indication == Indication.TOTAL_FAILED
                        : level != null && entry.getValue().equals(level.name()) && indication == Indication.TOTAL_PASSED;
                if (!ok) {
                    System.out.println(reports.getXmlSimpleReport());
                }
            }
            System.out.printf("%-6s %-26s expected %-18s got %s%n", ok ? "OK" : "FAIL", entry.getKey(), entry.getValue(), outcome);
            failures += ok ? 0 : 1;
        }
        System.out.println(failures == 0 ? "All " + sorted.size() + " documents validated as expected by EU DSS"
                : failures + " of " + sorted.size() + " documents did not validate as expected");
        System.exit(failures == 0 ? 0 : 1);
    }
}
