package de.makibytes.registerwerk.audit.web;

import de.makibytes.registerwerk.audit.AuditApi;
import de.makibytes.registerwerk.audit.api.AuditEventView;
import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuditController signed-export unit tests (Track 7-2)")
class AuditControllerTest {

    @Mock private AuditApi auditApi;
    @Mock private SigningKeyProvider signingKeyProvider;
    @Mock private de.makibytes.registerwerk.crypto.api.SignatureService signatures;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AuditEventView sampleEvent() {
        return new AuditEventView(UUID.randomUUID(), "ASSET_APPROVED", "Asset", UUID.randomUUID(),
                UUID.randomUUID(), "REGISTRY_ADMIN", Map.of("k", "v"), Instant.parse("2026-08-01T10:00:00Z"),
                42L, "deadbeef", "cafebabe");
    }

    private static final byte[] ED25519_PART = filled(64, (byte) 1);
    private static final byte[] ML_DSA_PART = filled(3309, (byte) 2);

    private static byte[] filled(int length, byte value) {
        byte[] bytes = new byte[length];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }

    private static final byte[] CONTAINER = new de.makibytes.registerwerk.crypto.api.CompositeSignature(
            de.makibytes.registerwerk.crypto.api.CryptoPurpose.AUDIT_EXPORT, List.of(
            new de.makibytes.registerwerk.crypto.api.CompositeSignature.Leg(
                    de.makibytes.registerwerk.crypto.api.AlgorithmId.ED25519, "audit-export-ed25519-1", ED25519_PART),
            new de.makibytes.registerwerk.crypto.api.CompositeSignature.Leg(
                    de.makibytes.registerwerk.crypto.api.AlgorithmId.ML_DSA_65, "audit-export-ml-dsa-65-1", ML_DSA_PART)))
            .encode();

    private ResponseEntity<String> signedExport() {
        AuditController controller = new AuditController(auditApi, objectMapper, Optional.of(signingKeyProvider), signatures);
        when(auditApi.findForExport(any(), any(), any(), any(), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(sampleEvent()));
        when(signatures.sign(eq(de.makibytes.registerwerk.crypto.api.CryptoPurpose.AUDIT_EXPORT), any()))
                .thenReturn(CONTAINER);
        when(signingKeyProvider.name()).thenReturn("GCP_KMS_ED25519_ML_DSA_65");
        return controller.exportEventsSigned(null, null, null, null, null, null, null, 10_000);
    }

    @Test
    @DisplayName("exportEventsSigned includes hash-chain columns and an RWS2 signature trailer that names its keys")
    void exportEventsSigned_configured_includesSignature() {
        ResponseEntity<String> response = signedExport();

        assertThat(response.getBody()).contains("sequenceNo", "entryHash", "entrySig", "42", "deadbeef", "cafebabe");
        assertThat(response.getHeaders().getFirst("X-Export-Signed")).isEqualTo("true");
        assertThat(response.getHeaders().getFirst("X-Export-Truncated")).isEqualTo("false");
        assertThat(response.getHeaders().getFirst("X-Export-Signature-Keys"))
                .isEqualTo("ed25519:audit-export-ed25519-1,ml-dsa-65:audit-export-ml-dsa-65-1");
        assertThat(response.getHeaders().getFirst("X-Audit-Signing-Key-Name")).isEqualTo("GCP_KMS_ED25519_ML_DSA_65");
        assertThat(response.getBody()).contains("# exportFormat=registerwerk-audit-export/4")
                .endsWith("# signature-rws2=" + java.util.Base64.getEncoder().encodeToString(CONTAINER) + "\r\n")
                .doesNotContain("# signature-ed25519=", "# signature-ml-dsa-65=");
    }

    @Test
    @DisplayName("the digest header and trailer are the SHA-384 of everything before the trailer, which is what is signed")
    void exportEventsSigned_digestCoversTheBodyBeforeTheTrailer() throws Exception {
        ResponseEntity<String> response = signedExport();

        String body = response.getBody();
        String signedPart = body.substring(0, body.indexOf("# digest-sha384="));
        byte[] expected = MessageDigest.getInstance("SHA-384")
                .digest(signedPart.getBytes(StandardCharsets.UTF_8));
        assertThat(response.getHeaders().getFirst("X-Export-Digest-SHA-384"))
                .isEqualTo(HexFormat.of().formatHex(expected));
        assertThat(body).contains("# digest-sha384=" + HexFormat.of().formatHex(expected));
        org.mockito.Mockito.verify(signatures).sign(de.makibytes.registerwerk.crypto.api.CryptoPurpose.AUDIT_EXPORT, expected);
    }

    @Test
    @DisplayName("exportEventsSigned falls back to an unsigned export when no signing key is configured")
    void exportEventsSigned_notConfigured_fallsBackUnsigned() {
        AuditController controller = new AuditController(auditApi, objectMapper, Optional.empty(), signatures);
        when(auditApi.findForExport(any(), any(), any(), any(), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(sampleEvent()));

        ResponseEntity<String> response = controller.exportEventsSigned(null, null, null, null, null, null, null, 10_000);

        assertThat(response.getHeaders().getFirst("X-Export-Signed")).isEqualTo("false");
        assertThat(response.getHeaders().getFirst("X-Export-Signature-Keys")).isNull();
        assertThat(response.getBody()).contains("sequenceNo");
    }

    @Test
    @DisplayName("signingKey reports the public key and metadata when configured")
    void signingKey_configured_returnsPublicKey() {
        AuditController controller = new AuditController(auditApi, objectMapper, Optional.of(signingKeyProvider), signatures);
        when(signingKeyProvider.name()).thenReturn("env-var-dev");
        when(signingKeyProvider.publicKeys()).thenReturn(
                new SigningKeyProvider.PublicKeys(new byte[]{1, 2}, new byte[]{3, 4}));
        Instant createdAt = Instant.parse("2026-01-01T00:00:00Z");
        when(signingKeyProvider.createdAt()).thenReturn(createdAt);

        ResponseEntity<AuditController.SigningKeyResponse> response = controller.signingKey();

        AuditController.SigningKeyResponse body = response.getBody();
        assertThat(body.configured()).isTrue();
        assertThat(body.name()).isEqualTo("env-var-dev");
        assertThat(body.ed25519PublicKeyBase64()).isEqualTo(java.util.Base64.getEncoder().encodeToString(new byte[]{1, 2}));
        assertThat(body.mlDsa65PublicKeyBase64()).isEqualTo(java.util.Base64.getEncoder().encodeToString(new byte[]{3, 4}));
        assertThat(body.createdAt()).isEqualTo(createdAt);
    }

    @Test
    @DisplayName("signingKey reports not-configured rather than 404 when no signing key is active")
    void signingKey_notConfigured_reportsFalse() {
        AuditController controller = new AuditController(auditApi, objectMapper, Optional.empty(), signatures);

        ResponseEntity<AuditController.SigningKeyResponse> response = controller.signingKey();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody().configured()).isFalse();
        assertThat(response.getBody().mlDsa65PublicKeyBase64()).isNull();
    }

    @Test
    @DisplayName("searchEvents forwards combined filters instead of silently ignoring date ranges")
    void searchEvents_combinedFilters_areApplied() {
        AuditController controller = new AuditController(auditApi, objectMapper, Optional.empty(), signatures);
        UUID subjectId = UUID.randomUUID();
        Instant from = Instant.parse("2026-08-01T00:00:00Z");
        Instant to = Instant.parse("2026-08-01T23:59:59Z");
        Pageable pageable = Pageable.ofSize(25);
        when(auditApi.findFiltered("ASSET", subjectId, "ASSET_APPROVED", null, from, to, pageable))
                .thenReturn(Page.empty(pageable));

        controller.searchEvents("ASSET", subjectId, "ASSET_APPROVED", null, from, to, pageable);

        verify(auditApi).findFiltered("ASSET", subjectId, "ASSET_APPROVED", null, from, to, pageable);
    }
}
