package de.makibytes.registerwerk.admin.web;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.admin.web.dto.RegisterCryptoKeyRequest;
import de.makibytes.registerwerk.crypto.web.dto.PublicCryptoKeyResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Crypto module - admin endpoints")
class CryptoAdminControllerTest {

    private final CryptoKeyAdmin service = mock(CryptoKeyAdmin.class);
    private final de.makibytes.registerwerk.crypto.api.AlgorithmOverrides overrides =
            mock(de.makibytes.registerwerk.crypto.api.AlgorithmOverrides.class);
    private final UUID adminId = UUID.randomUUID();
    private final Authentication auth = new UsernamePasswordAuthenticationToken(adminId.toString(), "n/a", List.of());

    /** The controller's constructor is package-private; this test lives in its package. */
    private final CryptoAdminController controller = new CryptoAdminController(service, mock(CryptoPolicy.class),
            mock(de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration.class), overrides);

    @Test
    @DisplayName("registering decodes the key, upper-cases the provider and records the acting admin")
    void register() {
        byte[] spki = {1, 2, 3, 4};
        CryptoKey saved = new CryptoKey("k1", CryptoPurpose.AUDIT_ROW, AlgorithmId.ED25519, "PKCS11", "pkcs11:token=x",
                spki, "sha256:00", adminId);
        when(service.register(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(saved);

        var response = controller.register(new RegisterCryptoKeyRequest("k1", "audit-row", "ED25519", "pkcs11",
                "pkcs11:token=x", Base64.getEncoder().encodeToString(spki)), auth);

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        verify(service).register(eq("k1"), eq(CryptoPurpose.AUDIT_ROW), eq(AlgorithmId.ED25519), eq("PKCS11"),
                eq("pkcs11:token=x"), eq(spki), eq(adminId), eq("REGISTRY_ADMIN"));
    }

    @Test
    @DisplayName("an unknown purpose, an unknown algorithm or a key that is not base64 is a client error")
    void badInput() {
        assertThatThrownBy(() -> controller.register(new RegisterCryptoKeyRequest(null, "audit-rows", "ed25519", "X1", null, "AAAA"), auth))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown purpose");
        assertThatThrownBy(() -> controller.register(new RegisterCryptoKeyRequest(null, "audit-row", "rot13", "X1", null, "AAAA"), auth))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown algorithm");
        assertThatThrownBy(() -> controller.register(new RegisterCryptoKeyRequest(null, "audit-row", "ed25519", "X1", null, "!!not base64!!"), auth))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("base64");
    }

    @Test
    @DisplayName("the public listing shows what verifies evidence, not where the private key lives")
    void publicViewHidesCustody() {
        CryptoKey key = new CryptoKey("k1", CryptoPurpose.AUDIT_ROW, AlgorithmId.ML_DSA_65, "AWS_KMS",
                "arn:aws:kms:eu-central-1:123456789012:key/secret-ref", new byte[]{9, 9}, "sha256:ab", adminId);

        PublicCryptoKeyResponse response = PublicCryptoKeyResponse.from(key);

        assertThat(response.toString()).doesNotContain("AWS_KMS").doesNotContain("arn:aws").doesNotContain("123456789012");
        assertThat(response.kid()).isEqualTo("k1");
        assertThat(response.algorithm()).isEqualTo("ml-dsa-65");
        assertThat(response.state()).isEqualTo("PENDING");
        assertThat(response.publicKey()).isEqualTo(Base64.getEncoder().encodeToString(new byte[]{9, 9}));
    }

    @Test
    @DisplayName("granting a break-glass override passes the algorithm, reason, window, actor and validated approver on")
    void grantOverride() {
        UUID approver = UUID.randomUUID();
        var saved = new de.makibytes.registerwerk.crypto.api.AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "freeze",
                adminId, approver, java.time.Instant.now().plusSeconds(1800));
        when(overrides.grant(AlgorithmId.ECDSA_SECP256K1, "freeze", 30, adminId, "REGISTRY_ADMIN", approver))
                .thenReturn(saved);

        var response = controller.grantOverride(
                new de.makibytes.registerwerk.admin.web.dto.AlgorithmOverrideRequest("ECDSA_SECP256K1", "freeze", 30),
                approver, auth);

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getBody().algorithm()).isEqualTo("ecdsa-secp256k1");
        assertThat(response.getBody().open()).isTrue();
        assertThat(response.getBody().approvedBy()).isEqualTo(approver);
    }

    @Test
    @DisplayName("revoking a break-glass override records the acting admin")
    void revokeOverride() {
        UUID id = UUID.randomUUID();
        var closed = new de.makibytes.registerwerk.crypto.api.AlgorithmOverride(AlgorithmId.ED25519, "x", adminId, null,
                java.time.Instant.now().plusSeconds(60));
        closed.revoke(adminId, java.time.Instant.now());
        when(overrides.revoke(id, adminId, "REGISTRY_ADMIN")).thenReturn(closed);

        var response = controller.revokeOverride(id, auth);

        assertThat(response.open()).isFalse();
        assertThat(response.revokedAt()).isNotNull();
    }
}
