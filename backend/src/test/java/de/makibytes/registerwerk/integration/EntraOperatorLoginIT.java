package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.auth.web.dto.LoginRequest;
import de.makibytes.registerwerk.auth.web.dto.LoginResponse;
import de.makibytes.registerwerk.stepup.internal.StepUpTokenIssuer;
import de.makibytes.registerwerk.stepup.web.dto.StepUpRequest;
import de.makibytes.registerwerk.stepup.web.dto.StepUpResponse;
import de.makibytes.registerwerk.stepup.web.dto.TotpEnrollmentConfirmRequest;
import de.makibytes.registerwerk.stepup.web.dto.TotpEnrollmentRequest;
import de.makibytes.registerwerk.stepup.web.dto.TotpEnrollmentResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * With Entra switched on, the operator portal still only has the built-in login. An operator must be able
 * to sign in, enrol an authenticator, step up and pass a protected action without any Entra token.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Operator sign-in and step-up with Entra enabled")
class EntraOperatorLoginIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    static final String ADMIN_EMAIL = "entra-operator@test.local";
    static final String ADMIN_PASSWORD = "Sup3rSecret!";

    @Autowired
    TestRestTemplate rest;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.entra-enabled", () -> "true");
        registry.add("registerwerk.auth.step-up.entra.auth-context-id", () -> "c1");
        registry.add("registerwerk.auth.default-admin.email", () -> ADMIN_EMAIL);
        registry.add("registerwerk.auth.default-admin.password", () -> ADMIN_PASSWORD);
        registry.add("registerwerk.auth.step-up.allow-unenrolled", () -> "false");
    }

    @Test
    @DisplayName("sign in, enrol, step up and pass a protected action")
    void operatorSignsInAndStepsUp() {
        ResponseEntity<LoginResponse> login = rest.postForEntity(
                "/api/v1/public/auth/login", new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD), LoginResponse.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        String session = AuthApiIT.extractSessionToken(login);
        // An unknown id: the action answers 404 once step-up has let the caller through.
        String protectedAction = "/api/v1/payment-rails/" + UUID.randomUUID() + "/disable";

        // Before stepping up: the local refusal (403), not an Entra claims challenge (401).
        assertThat(post(protectedAction, session, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        String secret = post("/api/v1/auth/step-up/enroll", session,
                new TotpEnrollmentRequest(ADMIN_PASSWORD), TotpEnrollmentResponse.class).getBody().secret();
        assertThat(post("/api/v1/auth/step-up/enroll/confirm", session,
                new TotpEnrollmentConfirmRequest(codeFor(secret, 0)), Void.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // Confirming used up the current time step, so take the next one.
        ResponseEntity<StepUpResponse> stepUp = post("/api/v1/auth/step-up", session,
                new StepUpRequest(codeFor(secret, 1), "TOTP", null), StepUpResponse.class);
        assertThat(stepUp.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(post(protectedAction, stepUp.getBody().stepUpToken(), null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private static String codeFor(String secret, long stepsAhead) {
        return StepUpTokenIssuer.generateTotp(secret, Instant.now().getEpochSecond() / 30 + stepsAhead);
    }

    private <T> ResponseEntity<T> post(String path, String bearer, Object body, Class<T> type) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(bearer);
        headers.setContentType(MediaType.APPLICATION_JSON);
        // Payment-rail writes require one; a fresh value per call, so nothing is replayed.
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), type);
    }
}
