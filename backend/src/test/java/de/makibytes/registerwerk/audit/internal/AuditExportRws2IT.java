package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.web.AuditController;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.SignatureService;
import de.makibytes.registerwerk.crypto.web.dto.PublicCryptoKeyResponse;
import de.makibytes.registerwerk.kyc.events.KycApprovedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.modulith.test.Scenario;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The signed export, end to end: the backend produces it, the crypto module and the offline Node verifier
 * ({@code scripts/verify-audit-export.mjs}, which shares nothing with the Java code but the golden vectors) both
 * accept it, and both react the same way when a key is compromised.
 */
@ApplicationModuleTest(extraIncludes = "crypto")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Audit export format 4 - RWS2 trailer, checked by the crypto module and by the offline verifier")
class AuditExportRws2IT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.default-admin.email", () -> "admin@test.local");
        registry.add("registerwerk.auth.default-admin.password", () -> "Sup3rSecret!");
        registry.add("registerwerk.audit.signing.provider", () -> "ENV_VAR");
        registry.add("registerwerk.audit.signing.seed", () -> "export-test-seed");
    }

    @Autowired AuditController controller;
    @Autowired SignatureService signatures;
    @Autowired CryptoKeyAdmin keys;
    @Autowired JdbcTemplate jdbc;
    @Autowired tools.jackson.databind.ObjectMapper json;

    private static String export;

    private static final Path SCRIPT = Path.of("..", "scripts", "verify-audit-export.mjs").toAbsolutePath().normalize();

    private ResponseEntity<String> signedExport() {
        return controller.exportEventsSigned(null, null, null, null, null, null, null, 10_000);
    }

    private static boolean nodeCanVerify() {
        try {
            Process process = new ProcessBuilder("node", "-e", "process.exit(Number(process.versions.node.split('.')[0]) >= 24 ? 0 : 1)")
                    .redirectErrorStream(true).start();
            return process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** @return exit status and output of the offline verifier */
    private record NodeRun(int status, String output) {}

    private NodeRun verifyOffline(String exportText) throws Exception {
        Path dir = Files.createTempDirectory("registerwerk-export-it");
        try {
            Files.writeString(dir.resolve("export.csv"), exportText, StandardCharsets.UTF_8);
            List<PublicCryptoKeyResponse> publicKeys = keys.list().stream().map(PublicCryptoKeyResponse::from).toList();
            Files.writeString(dir.resolve("keys.json"), json.writeValueAsString(publicKeys), StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", SCRIPT.toString(), dir.resolve("export.csv").toString(),
                    dir.resolve("keys.json").toString()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
            return new NodeRun(process.exitValue(), output);
        } finally {
            try (var files = Files.list(dir)) {
                files.forEach(f -> f.toFile().delete());
            }
            dir.toFile().delete();
        }
    }

    @Test
    @Order(1)
    @DisplayName("the export ends with an RWS2 trailer that names its keys, and the crypto module accepts it as evidence")
    void exportIsRws2(Scenario scenario) {
        UUID subject = UUID.randomUUID();
        scenario.publish(new KycApprovedEvent(subject, UUID.randomUUID(), "REGISTRY_ADMIN", Map.of()))
                .andWaitForStateChange(() -> jdbc.queryForObject(
                        "SELECT count(*) FROM audit_event WHERE subject_id = ?", Integer.class, subject))
                .andVerify(c -> assertThat(c).isGreaterThan(0));

        ResponseEntity<String> response = signedExport();
        export = response.getBody();

        assertThat(response.getHeaders().getFirst("X-Export-Signed")).isEqualTo("true");
        assertThat(response.getHeaders().getFirst("X-Export-Signature-Keys")).startsWith("ed25519:audit-export-ed25519-")
                .contains(",ml-dsa-65:audit-export-ml-dsa-65-");
        assertThat(export).contains("# exportFormat=registerwerk-audit-export/4").contains("# signature-rws2=");
        int trailerAt = export.indexOf("# digest-sha384=");
        byte[] digest = sha384(export.substring(0, trailerAt));
        String encoded = export.substring(export.indexOf("# signature-rws2=") + "# signature-rws2=".length()).trim();
        byte[] container = Base64.getDecoder().decode(encoded);
        assertThat(CompositeSignature.decode(container).purpose()).isEqualTo(CryptoPurpose.AUDIT_EXPORT);
        assertThat(signatures.verify(CryptoPurpose.AUDIT_EXPORT, digest, container).isEvidence()).isTrue();
    }

    @Test
    @Order(2)
    @DisplayName("the offline verifier accepts the real export, and refuses it after a single changed byte")
    void offlineVerifierAgrees() throws Exception {
        assumeTrue(nodeCanVerify(), "needs Node 24 or newer on the path");

        NodeRun clean = verifyOffline(export);
        assertThat(clean.status()).as(clean.output()).isZero();
        assertThat(clean.output()).contains("VERIFIED").doesNotContain("degraded");

        NodeRun tampered = verifyOffline(export.replaceFirst("KYC_APPROVED", "KYC_REJECTED_"));
        assertThat(tampered.status()).isEqualTo(1);
        assertThat(tampered.output()).contains("does not match its digest");
    }

    @Test
    @Order(3)
    @DisplayName("a compromised export key degrades the earlier export in both implementations; new exports fail closed")
    void compromiseIsSeenByBoth() throws Exception {
        CryptoKey ed = keys.list().stream().filter(k -> k.getPurposeId().equals(CryptoPurpose.AUDIT_EXPORT.id())
                && k.getAlgorithmId().equals("ed25519")).findFirst().orElseThrow();

        keys.markCompromised(ed.getKid(), "advisory", null, null, "SYSTEM", UUID.randomUUID());

        String encoded = export.substring(export.indexOf("# signature-rws2=") + "# signature-rws2=".length()).trim();
        byte[] digest = sha384(export.substring(0, export.indexOf("# digest-sha384=")));
        assertThat(signatures.verify(CryptoPurpose.AUDIT_EXPORT, digest, Base64.getDecoder().decode(encoded)).outcome())
                .isEqualTo(SignatureService.Outcome.DEGRADED_EVIDENCE);
        assumeTrue(nodeCanVerify(), "needs Node 24 or newer on the path");
        NodeRun offline = verifyOffline(export);
        assertThat(offline.status()).as(offline.output()).isZero();
        assertThat(offline.output()).contains("VERIFIED (degraded").contains("VALID_COMPROMISED_KEY");

        assertThatThrownBy(this::signedExport).hasMessageContaining("ed25519");
    }

    private static byte[] sha384(String text) {
        try {
            return java.security.MessageDigest.getInstance("SHA-384").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
