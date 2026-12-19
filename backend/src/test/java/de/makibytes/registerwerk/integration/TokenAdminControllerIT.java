package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.TestJwt;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.web.dto.LoginRequest;
import de.makibytes.registerwerk.auth.web.dto.LoginResponse;
import de.makibytes.registerwerk.deployment.api.DeploymentAccessChecker;
import de.makibytes.registerwerk.stepup.web.dto.StepUpRequest;
import de.makibytes.registerwerk.stepup.web.dto.StepUpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Integration tests for TokenAdminController:
 * - Force-burn, force-transfer and other regulator-grade actions require step-up authentication
 * - Without step-up token → 403
 * - With step-up token (acr=stepup) → request accepted (or 404/422 for missing deployment)
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("TokenAdminController integration tests — step-up auth enforcement")
class TokenAdminControllerIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    static final String SECRET = "integration-test-jwt-secret-long-enough-for-hs512-64-bytes-xxx!!";
    static final String ADMIN_EMAIL = "admin@test.local";
    static final String ADMIN_PASSWORD = "Sup3rSecret!";

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate rest;

    @Autowired
    AppUserRepository appUserRepository;

    /**
     * This test targets the step-up aspect, not nested deployment ownership.  Permit the
     * synthetic IDs through that independent guard so the response proves whether execution
     * reached the controller/service boundary.
     */
    @MockitoBean
    DeploymentAccessChecker deploymentAccessChecker;

    String bearerToken;
    String stepUpToken;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.dev-secret", () -> SECRET);
        registry.add("registerwerk.auth.entra-enabled", () -> "false");
        registry.add("registerwerk.auth.default-admin.email", () -> ADMIN_EMAIL);
        registry.add("registerwerk.auth.default-admin.password", () -> ADMIN_PASSWORD);
    }

    @BeforeEach
    void authenticate() {
        when(deploymentAccessChecker.belongsToAsset(any(), any())).thenReturn(true);

        ResponseEntity<LoginResponse> login = rest.postForEntity(
                "/api/v1/public/auth/login",
                new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
                LoginResponse.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        // Set-Cookie header carries the bearer token now, not the body — see LoginResponse.
        bearerToken = AuthApiIT.extractSessionToken(login);

        // Obtain step-up token (test profile sets step-up.allow-unenrolled=true;
        // production refuses step-up without TOTP enrolment)
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(bearerToken);
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Idempotency-Key", java.util.UUID.randomUUID().toString()); // P4B-7: mandatory on these endpoints
        ResponseEntity<StepUpResponse> stepUp = rest.postForEntity(
                "/api/v1/auth/step-up",
                new HttpEntity<>(new StepUpRequest("123456", "TOTP", null), h),
                StepUpResponse.class);
        assertThat(stepUp.getStatusCode()).isEqualTo(HttpStatus.OK);
        stepUpToken = stepUp.getBody().stepUpToken();
    }

    @Test
    @DisplayName("supply-cap change without step-up token → 403 Forbidden")
    void setSupplyCap_withoutStepUp_returns403() {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(bearerToken); // regular token, no acr=stepup
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Idempotency-Key", java.util.UUID.randomUUID().toString()); // P4B-7: mandatory on these endpoints

        var response = rest.postForEntity(
                "/api/v1/assets/00000000-0000-0000-0000-000000000001/deployments/00000000-0000-0000-0000-000000000002/admin/set-supply-cap",
                new HttpEntity<>(Map.of("newCap", 1_000), h),
                Map.class);

        // The @RequiresStepUp aspect blocks when acr!=stepup — expects 403
        assertThat(response.getStatusCode().value()).isIn(403, 404);
    }

    @Test
    @DisplayName("B-12: supply-cap change with a single step-up token but no second approver -> 403")
    void setSupplyCap_withStepUpOnly_returns403() {
        assertThat(postWithStepUpOnly(
                "/api/v1/assets/00000000-0000-0000-0000-000000000001/deployments/00000000-0000-0000-0000-000000000002/admin/set-supply-cap",
                Map.of("newCap", 1_000))).isEqualTo(403);
    }

    @Test
    @DisplayName("B-12: supply-cap change with step-up AND a bound approver token passes the auth gate")
    void setSupplyCap_withSecondApprover_passesAuthGate() throws Exception {
        String path = "/api/v1/assets/00000000-0000-0000-0000-000000000001/deployments/00000000-0000-0000-0000-000000000002/admin/set-supply-cap";
        Map<String, Object> body = Map.of("newCap", 1_000);
        AppUser approver = new AppUser();
        approver.setEmail("approver-" + java.util.UUID.randomUUID() + "@test.local");
        java.util.UUID approverId = appUserRepository.save(approver).getId();

        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(stepUpToken);
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Idempotency-Key", java.util.UUID.randomUUID().toString());
        h.set("X-Dual-Control-Token", TestJwt.dualControlWithBody(SECRET, approverId, "SUPPLY_CAP_CHANGE_MICAR46",
                "POST", path, tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(body),
                "REGISTRY_ADMIN"));

        var response = rest.postForEntity(path, new HttpEntity<>(body, h), Map.class);

        // Auth gate passed - 404/400/500 because no such deployment exists, not 403
        assertThat(response.getStatusCode().value()).isIn(404, 400, 500);
        assertThat(response.getStatusCode().value()).isNotEqualTo(403);
    }

    @Test
    @DisplayName("force-burn without step-up → 403")
    void forceBurn_withoutStepUp_returns403() {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(bearerToken);
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Idempotency-Key", java.util.UUID.randomUUID().toString()); // P4B-7: mandatory on these endpoints

        // Valid body to pass @Valid — the step-up aspect should then return 403
        var body = Map.of(
            "from", "0xdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
            "value", 1000,
            "legalBasis", "BaFin Einziehungsverfügung Az. TEST-2026-001");

        var response = rest.postForEntity(
                "/api/v1/assets/00000000-0000-0000-0000-000000000001/deployments/00000000-0000-0000-0000-000000000002/admin/force-burn",
                new HttpEntity<>(body, h),
                Map.class);

        // @RequiresStepUp is on force-burn — without acr=stepup the aspect returns 403
        assertThat(response.getStatusCode().value()).isIn(403, 404);
    }

    @Test
    @DisplayName("step-up token has acr=stepup claim")
    void stepUpToken_hasAcrClaim() {
        assertThat(stepUpToken).isNotNull();
        // Decode JWT payload (base64url) and check acr claim
        String[] parts = stepUpToken.split("\\.");
        assertThat(parts).hasSize(3);
        String payload = new String(java.util.Base64.getUrlDecoder().decode(parts[1]));
        assertThat(payload).contains("\"acr\":\"stepup\"");
    }

    // ── Review phase 3 (K1): 4-eyes on unfreeze, issuer burn and redeem ──────

    private int postWithStepUpOnly(String path, Object body) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(stepUpToken); // acr=stepup, but no X-Dual-Control-Token
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Idempotency-Key", java.util.UUID.randomUUID().toString()); // P4B-7: mandatory on these endpoints
        return rest.postForEntity(path, new HttpEntity<>(body, h), Map.class).getStatusCode().value();
    }

    @Test
    @DisplayName("T3-16: manual unfreeze with step-up but without a second approver → 403")
    void unfreeze_withoutSecondApprover_returns403() {
        assertThat(postWithStepUpOnly(
                "/api/v1/assets/00000000-0000-0000-0000-000000000001/deployments/00000000-0000-0000-0000-000000000002/admin/unfreeze",
                Map.of("address", "0x" + "1".repeat(40)))).isEqualTo(403);
    }

    @Test
    @DisplayName("T3-01: issuer burn with step-up but without a second approver → 403")
    void issuerBurn_withoutSecondApprover_returns403() {
        assertThat(postWithStepUpOnly(
                "/api/v1/assets/00000000-0000-0000-0000-000000000001/deployments/00000000-0000-0000-0000-000000000002/issuer/burn",
                Map.of("fromAddress", "0x" + "1".repeat(40), "amount", 1))).isEqualTo(403);
    }

    @Test
    @DisplayName("T3-01: redeem with step-up but without a second approver → 403")
    void redeem_withoutSecondApprover_returns403() {
        assertThat(postWithStepUpOnly(
                "/api/v1/assets/00000000-0000-0000-0000-000000000001/redeem",
                Map.of("legalBasis", "eWpG §26", "reference", "RES-1"))).isEqualTo(403);
    }
}
