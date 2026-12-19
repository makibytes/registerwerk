package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.TestJwt;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.JwtMintingService;
import de.makibytes.registerwerk.auth.api.RegisterwerkAuthProperties;
import de.makibytes.registerwerk.auth.web.dto.LoginRequest;
import de.makibytes.registerwerk.auth.web.dto.LoginResponse;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JWT_DEV_SECRET replaced while JWT_PREVIOUS_SECRETS carries the old one, through the real Spring wiring and the real
 * security filter chain: sessions signed before the rotation keep working, everything else is still refused.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Token key rotation - JWT_PREVIOUS_SECRETS through the security filter chain")
class TokenKeyRotationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    private static final String ADMIN_EMAIL = "rotation-admin@test.local";
    private static final String PASSWORD = "Sup3rSecret!";
    private static final String NEW = "rotated-in-secret-for-the-token-ring-it-long-enough-for-hs512-64-bytes!!";
    private static final String OLD = "rotated-out-secret-for-the-token-ring-it-long-enough-for-hs512-64-bytes!";
    private static final String UNRELATED = "never-configured-secret-for-the-token-ring-it-long-enough-for-hs512-64!";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        r.add("registerwerk.auth.entra-enabled", () -> "false");
        r.add("registerwerk.auth.default-admin.email", () -> ADMIN_EMAIL);
        r.add("registerwerk.auth.default-admin.password", () -> PASSWORD);
        r.add("registerwerk.auth.dev-secret", () -> NEW);
        r.add("registerwerk.auth.previous-secrets", () -> OLD);
    }

    @Autowired TestRestTemplate rest;
    @Autowired AppUserRepository users;
    @Autowired MeterRegistry meters;

    private HttpStatus get(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return HttpStatus.valueOf(rest.exchange("/api/v1/admin/crypto/policy", HttpMethod.GET, new HttpEntity<>(headers),
                String.class).getStatusCode().value());
    }

    private JwtMintingService signingWith(String secret) {
        RegisterwerkAuthProperties props = new RegisterwerkAuthProperties();
        props.setDevSecret(secret);
        props.setTokenTtlSeconds(3600L);
        return new JwtMintingService(props);
    }

    private double count(String source) {
        var counter = meters.find("registerwerk_auth_token_verifications_total").tag("source", source).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @DisplayName("a login signs with the new secret; a session signed with the old one before the rotation still works")
    void rotationKeepsExistingSessions() {
        ResponseEntity<LoginResponse> login = rest.postForEntity("/api/v1/public/auth/login",
                new LoginRequest(ADMIN_EMAIL, PASSWORD), LoginResponse.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        String fresh = AuthApiIT.extractSessionToken(login);
        AppUser admin = users.findByEmailIgnoreCase(ADMIN_EMAIL).orElseThrow();
        String signedBeforeRotation = signingWith(OLD).mint(admin);
        double previousBefore = count("local-previous-key");

        assertThat(get(fresh)).isEqualTo(HttpStatus.OK);
        assertThat(get(signedBeforeRotation)).isEqualTo(HttpStatus.OK);

        assertThat(count("local-previous-key")).as("the use of the verify-only secret is visible").isEqualTo(previousBefore + 1);
    }

    @Test
    @DisplayName("a token without a kid (minted before key ids existed) still verifies")
    void legacyTokenWithoutKid() {
        UUID adminId = users.findByEmailIgnoreCase(ADMIN_EMAIL).orElseThrow().getId();

        assertThat(get(TestJwt.mint(NEW, adminId, false, null, null, "REGISTRY_ADMIN"))).isEqualTo(HttpStatus.OK);
        assertThat(get(TestJwt.mint(OLD, adminId, false, null, null, "REGISTRY_ADMIN"))).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("a secret that is not in the ring is refused, signed in the same shape")
    void unrelatedSecretIsRefused() {
        AppUser admin = users.findByEmailIgnoreCase(ADMIN_EMAIL).orElseThrow();

        assertThat(get(signingWith(UNRELATED).mint(admin))).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(TestJwt.mint(UNRELATED, admin.getId(), false, null, null, "REGISTRY_ADMIN"))).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
