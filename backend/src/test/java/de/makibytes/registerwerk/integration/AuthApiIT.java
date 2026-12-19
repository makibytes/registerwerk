package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.customer.api.ClientCategory;
import de.makibytes.registerwerk.customer.api.EntityStatus;
import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.auth.web.dto.LoginRequest;
import de.makibytes.registerwerk.auth.web.dto.LoginResponse;
import de.makibytes.registerwerk.admin.web.dto.ImpersonateResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Auth API integration tests")
class AuthApiIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    private static final String ADMIN_EMAIL = "admin@test.local";
    private static final String ADMIN_PASSWORD = "Sup3rSecret!";

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        // Use HS512 dev decoder (not a real OIDC issuer)
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.entra-enabled", () -> "false");
        registry.add("registerwerk.auth.default-admin.email", () -> ADMIN_EMAIL);
        registry.add("registerwerk.auth.default-admin.password", () -> ADMIN_PASSWORD);
        registry.add("registerwerk.cors.allowed-origins", () ->
            "http://nibbler.local:4200,http://nibbler.local:4201");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private AssetRepository assetRepository;

    @Autowired
    private LegalEntityRepository legalEntityRepository;

    @Autowired
    private AppUserRepository appUserRepository;

    @LocalServerPort
    private int port;

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    @Test
    @DisplayName("Valid admin credentials set an httpOnly session cookie and return profile claims")
    void validLogin_returnsToken() {
        ResponseEntity<LoginResponse> response = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        // No token in the body — it's the rw_session cookie now (SessionCookieService), so no
        // script running on the page (including an XSS payload) can read it.
        assertThat(extractSessionToken(response)).isNotBlank();
        assertThat(response.getBody().roles()).containsExactly("REGISTRY_ADMIN");
    }

    @Test
    @DisplayName("Valid login from a configured remote frontend origin is allowed")
    void validLogin_fromConfiguredRemoteOrigin_returnsOk() {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin("http://nibbler.local:4200");

        ResponseEntity<LoginResponse> response = restTemplate.exchange(
            url("/api/v1/public/auth/login"),
            HttpMethod.POST,
            new HttpEntity<>(new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD), headers),
            LoginResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getAccessControlAllowOrigin()).isEqualTo("http://nibbler.local:4200");
        assertThat(response.getHeaders().getAccessControlAllowCredentials()).isTrue();
    }

    @Test
    @DisplayName("Fresh login clears an orphaned admin restore cookie")
    void freshLogin_clearsOrphanedAdminRestoreCookie() {
        ResponseEntity<LoginResponse> firstLogin = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );

        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "rw_admin_session=" + extractSessionToken(firstLogin));
        ResponseEntity<LoginResponse> secondLogin = restTemplate.exchange(
            url("/api/v1/public/auth/login"),
            HttpMethod.POST,
            new HttpEntity<>(new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD), headers),
            LoginResponse.class
        );

        assertThat(secondLogin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(setCookies(secondLogin)).anyMatch(cookie ->
            cookie.startsWith("rw_admin_session=;") && cookie.contains("Max-Age=0"));
    }

    @Test
    @DisplayName("Asset responses serialize target-market categories after the service transaction closes")
    void assetResponses_serializeTargetMarketCategories() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        LegalEntity issuer = new LegalEntity();
        issuer.setEntityNumber("ISS-" + suffix);
        issuer.setType(EntityType.ISSUER);
        issuer.setStatus(EntityStatus.ACTIVE);
        issuer.setCurrentName("Target Market Test Issuer");
        issuer = legalEntityRepository.saveAndFlush(issuer);

        Asset asset = new Asset();
        asset.setAssetNumber("AST-" + suffix);
        asset.setIssuerId(issuer.getId());
        asset.setName("Target Market Test Asset");
        asset.setTokenStandard(TokenStandard.ERC20);
        asset.setTargetMarketCategories(Set.of(ClientCategory.PROFESSIONAL));
        assetRepository.saveAndFlush(asset);

        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(extractSessionToken(loginResponse));
        ResponseEntity<String> response = restTemplate.exchange(
            url("/api/v1/assets?issuerId=" + issuer.getId()),
            HttpMethod.GET,
            new HttpEntity<>(headers),
            String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"targetMarketCategories\":[\"PROFESSIONAL\"]");

        ResponseEntity<String> singleResponse = restTemplate.exchange(
            url("/api/v1/assets/" + asset.getId()),
            HttpMethod.GET,
            new HttpEntity<>(headers),
            String.class
        );
        assertThat(singleResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(singleResponse.getBody()).contains("\"targetMarketCategories\":[\"PROFESSIONAL\"]");
    }

    @Test
    @DisplayName("Impersonation stashes and restores the admin session without restoring an impersonation token")
    void impersonationSession_restoresOnlyTheOriginalAdminSession() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        LegalEntity target = new LegalEntity();
        target.setEntityNumber("ISS-" + suffix);
        target.setType(EntityType.ISSUER);
        target.setStatus(EntityStatus.ACTIVE);
        target.setCurrentName("Impersonation Test Issuer");
        target = legalEntityRepository.saveAndFlush(target);

        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        String adminToken = extractSessionToken(loginResponse);

        ImpersonateResponse started = startImpersonation(adminToken, target.getId());
        assertThat(started.mode()).isEqualTo("READ_ONLY");
        assertThat(started.handoffUrl()).contains("#code=").doesNotContain("token=");

        HttpHeaders exchangeHeaders = new HttpHeaders();
        exchangeHeaders.add(HttpHeaders.COOKIE, "rw_session=" + adminToken);
        ResponseEntity<LoginResponse> exchangeResponse = restTemplate.exchange(
            url("/api/v1/public/auth/impersonate"),
            HttpMethod.POST,
            new HttpEntity<>(java.util.Map.of("code", handoffCode(started)), exchangeHeaders),
            LoginResponse.class
        );
        String impersonationToken = extractSessionToken(exchangeResponse);
        assertThat(extractCookieValue(exchangeResponse, "rw_admin_session")).isEqualTo(adminToken);
        assertThat(exchangeResponse.getBody()).isNotNull();
        assertThat(exchangeResponse.getBody().impersonating()).isTrue();

        // An impersonation token is never a restorable admin session. This models a stale or
        // nested handoff cookie and must fail closed rather than leave the user impersonating.
        HttpHeaders invalidExitHeaders = new HttpHeaders();
        invalidExitHeaders.setBearerAuth(impersonationToken);
        invalidExitHeaders.add(HttpHeaders.COOKIE,
            "rw_session=" + impersonationToken + "; rw_admin_session=" + impersonationToken);
        ResponseEntity<Void> invalidExit = restTemplate.exchange(
            url("/api/v1/auth/exit-impersonation"),
            HttpMethod.POST,
            new HttpEntity<>(invalidExitHeaders),
            Void.class
        );
        assertThat(invalidExit.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(setCookies(invalidExit)).anyMatch(cookie -> cookie.startsWith("rw_session=;") && cookie.contains("Max-Age=0"));
        assertThat(setCookies(invalidExit)).anyMatch(cookie -> cookie.startsWith("rw_admin_session=;") && cookie.contains("Max-Age=0"));

        // Exiting ends (and revokes) the first impersonation session, so start a fresh one.
        ImpersonateResponse second = startImpersonation(adminToken, target.getId());
        HttpHeaders secondExchangeHeaders = new HttpHeaders();
        secondExchangeHeaders.add(HttpHeaders.COOKIE, "rw_session=" + adminToken);
        String secondToken = extractSessionToken(restTemplate.exchange(
            url("/api/v1/public/auth/impersonate"), HttpMethod.POST,
            new HttpEntity<>(java.util.Map.of("code", handoffCode(second)), secondExchangeHeaders),
            LoginResponse.class));

        HttpHeaders exitHeaders = new HttpHeaders();
        exitHeaders.setBearerAuth(secondToken);
        exitHeaders.add(HttpHeaders.COOKIE,
            "rw_session=" + secondToken + "; rw_admin_session=" + adminToken);
        ResponseEntity<Void> exitResponse = restTemplate.exchange(
            url("/api/v1/auth/exit-impersonation"),
            HttpMethod.POST,
            new HttpEntity<>(exitHeaders),
            Void.class
        );
        assertThat(exitResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(extractSessionToken(exitResponse)).isEqualTo(adminToken);

        HttpHeaders restoredHeaders = new HttpHeaders();
        restoredHeaders.setBearerAuth(adminToken);
        ResponseEntity<LoginResponse> restoredSession = restTemplate.exchange(
            url("/api/v1/auth/session"),
            HttpMethod.GET,
            new HttpEntity<>(restoredHeaders),
            LoginResponse.class
        );
        assertThat(restoredSession.getBody()).isNotNull();
        assertThat(restoredSession.getBody().impersonating()).isFalse();
        assertThat(restoredSession.getBody().roles()).contains("REGISTRY_ADMIN");
    }

    @Test
    @DisplayName("Exit impersonation does not log out a session that is not impersonating")
    void exitImpersonation_fromRegularAdmin_keepsSession() {
        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        String adminToken = extractSessionToken(loginResponse);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(adminToken);
        headers.add(HttpHeaders.COOKIE, "rw_session=" + adminToken);
        ResponseEntity<Void> response = restTemplate.exchange(
            url("/api/v1/auth/exit-impersonation"),
            HttpMethod.POST,
            new HttpEntity<>(headers),
            Void.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(setCookies(response)).noneMatch(cookie -> cookie.startsWith("rw_session="));
        assertThat(setCookies(response)).anyMatch(cookie -> cookie.startsWith("rw_admin_session=;") && cookie.contains("Max-Age=0"));
    }

    @Test
    @DisplayName("Impersonation refuses a non-active target entity")
    void impersonation_nonActiveEntity_isForbidden() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        LegalEntity suspended = new LegalEntity();
        suspended.setEntityNumber("ISS-" + suffix);
        suspended.setType(EntityType.ISSUER);
        suspended.setStatus(EntityStatus.SUSPENDED);
        suspended.setCurrentName("Suspended Test Issuer");
        suspended = legalEntityRepository.saveAndFlush(suspended);

        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(stepUpToken(extractSessionToken(loginResponse)));
        ResponseEntity<String> response = restTemplate.exchange(
            url("/api/v1/impersonation"),
            HttpMethod.POST,
            new HttpEntity<>(java.util.Map.of("entityId", suspended.getId(), "reason", REASON), headers),
            String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("A disabled admin's already-issued token cannot start impersonation")
    void impersonation_disabledAdminIsForbidden() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        LegalEntity target = new LegalEntity();
        target.setEntityNumber("ISS-" + suffix);
        target.setType(EntityType.ISSUER);
        target.setStatus(EntityStatus.ACTIVE);
        target.setCurrentName("Active Test Issuer");
        target = legalEntityRepository.saveAndFlush(target);

        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        assertThat(loginResponse.getBody()).isNotNull();
        AppUser admin = appUserRepository.findById(UUID.fromString(loginResponse.getBody().userId()))
            .orElseThrow();
        String stepUp = stepUpToken(extractSessionToken(loginResponse));
        admin.setEnabled(false);
        appUserRepository.saveAndFlush(admin);

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(stepUp);
            ResponseEntity<String> response = restTemplate.exchange(
                url("/api/v1/impersonation"),
                HttpMethod.POST,
                new HttpEntity<>(java.util.Map.of("entityId", target.getId(), "reason", REASON), headers),
                String.class
            );

            // The session guard now rejects the disabled account's token before the service runs.
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        } finally {
            // The seeded administrator is shared by this integration-test class; always restore
            // it so method ordering cannot turn this into a source of unrelated failures.
            admin.setEnabled(true);
            appUserRepository.saveAndFlush(admin);
            // Re-enabling revokes tokens issued up to the next full second; let it pass so the
            // next test's fresh login is not caught by the cut-off.
            sleepPastRevocationBoundary();
        }
    }

    @Test
    @DisplayName("Minted token authorizes a protected API call")
    void mintedToken_authorizesProtectedEndpoint() {
        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        assertThat(loginResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = extractSessionToken(loginResponse);

        // Sent as an explicit Authorization header rather than replaying the Set-Cookie value —
        // proves the resource server's normal header-based bearer auth still works standalone
        // (SessionCookieAuthorizationHeaderFilter only kicks in when no such header is present).
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<String> apiResponse = restTemplate.exchange(
            url("/api/v1/entities"),
            HttpMethod.GET,
            new HttpEntity<>(headers),
            String.class
        );

        assertThat(apiResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("Session cookie alone (no Authorization header) authorizes a protected API call")
    void sessionCookie_authorizesProtectedEndpoint() {
        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        String token = extractSessionToken(loginResponse);

        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "rw_session=" + token);
        ResponseEntity<String> apiResponse = restTemplate.exchange(
            url("/api/v1/entities"),
            HttpMethod.GET,
            new HttpEntity<>(headers),
            String.class
        );

        assertThat(apiResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("Cookie-authenticated requests keep the CSRF token, so a write sent while a page loads is not refused")
    void sessionCookie_keepsTheCsrfTokenAcrossRequests() {
        // The token used to be replaced on every cookie-authenticated request. A write whose header was read just
        // before a concurrent read swapped the cookie was then refused, and the portal signed the user out.
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "rw_session=" + loginSessionToken() + "; XSRF-TOKEN=the-token");

        ResponseEntity<String> read = restTemplate.exchange(
            url("/api/v1/entities"), HttpMethod.GET, new HttpEntity<>(headers), String.class);

        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(setCookies(read)).noneMatch(cookie -> cookie.startsWith("XSRF-TOKEN="));

        headers.set("X-XSRF-TOKEN", "the-token");
        for (int write = 0; write < 2; write++) {
            ResponseEntity<Void> written = restTemplate.exchange(
                url("/api/v1/auth/exit-impersonation"), HttpMethod.POST, new HttpEntity<>(headers), Void.class);

            assertThat(written.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(setCookies(written)).noneMatch(cookie -> cookie.startsWith("XSRF-TOKEN="));
        }
    }

    @Test
    @DisplayName("Signing in and signing out replace the CSRF token, so one planted beforehand does not survive")
    void startingAndEndingASession_replacesTheCsrfToken() {
        HttpHeaders before = new HttpHeaders();
        before.add(HttpHeaders.COOKIE, "XSRF-TOKEN=planted-token");
        before.set("X-XSRF-TOKEN", "planted-token");

        ResponseEntity<LoginResponse> login = restTemplate.exchange(
            url("/api/v1/public/auth/login"), HttpMethod.POST,
            new HttpEntity<>(new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD), before), LoginResponse.class);

        String signedIn = newCsrfToken(login);
        assertThat(signedIn).isNotEqualTo("planted-token");

        HttpHeaders session = new HttpHeaders();
        session.add(HttpHeaders.COOKIE, "rw_session=" + extractSessionToken(login) + "; XSRF-TOKEN=" + signedIn);
        ResponseEntity<Void> logout = restTemplate.exchange(
            url("/api/v1/public/auth/logout"), HttpMethod.POST, new HttpEntity<>(session), Void.class);

        assertThat(newCsrfToken(logout)).isNotEqualTo(signedIn);
    }

    private String loginSessionToken() {
        return extractSessionToken(restTemplate.postForEntity(
            url("/api/v1/public/auth/login"), new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD), LoginResponse.class));
    }

    /** The token the browser ends up with: the value of the last XSRF-TOKEN cookie in the response. */
    private static String newCsrfToken(ResponseEntity<?> response) {
        List<String> values = setCookies(response).stream()
            .filter(cookie -> cookie.startsWith("XSRF-TOKEN="))
            .map(cookie -> cookie.substring("XSRF-TOKEN=".length()).split(";", 2)[0])
            .toList();
        assertThat(values).as("a new XSRF-TOKEN cookie").isNotEmpty();
        assertThat(values.getLast()).isNotBlank();
        return values.getLast();
    }

    @Test
    @DisplayName("A cacheable public read must not set the per-client XSRF-TOKEN cookie; the bootstrap read still does")
    void publicReads_setTheCsrfCookieOnlyOnTheBootstrapRead() {
        // Kong's proxy-cache stores public GETs for 30 s and replays their headers: a cookie on one of them would
        // be handed to every client. The SPAs' first call (auth/config, never cached) issues each browser's own.
        ResponseEntity<String> bootstrap = restTemplate.getForEntity(url("/api/v1/public/auth/config"), String.class);
        assertThat(setCookies(bootstrap)).anyMatch(cookie -> cookie.startsWith("XSRF-TOKEN="));

        ResponseEntity<String> cacheable = restTemplate.getForEntity(
            url("/api/v1/public/platform-capabilities"), String.class);
        assertThat(cacheable.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(setCookies(cacheable)).noneMatch(cookie -> cookie.startsWith("XSRF-TOKEN="));
    }

    @Test
    @DisplayName("A signed-in browser's public read leaves the XSRF-TOKEN cookie alone, so its next write still works")
    void publicReads_withASessionCookie_leaveTheCsrfCookieAlone() {
        // A public read used to authenticate from the session cookie, which made Spring expire the CSRF token
        // without issuing a new one: the new-issuance wizard reads /public/jurisdictions and then could not submit.
        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "rw_session=" + extractSessionToken(loginResponse) + "; XSRF-TOKEN=the-token");

        for (String path : List.of("/api/v1/public/jurisdictions", "/api/v1/public/platform-capabilities",
                "/api/v1/public/auth/config")) {
            ResponseEntity<String> read = restTemplate.exchange(
                url(path), HttpMethod.GET, new HttpEntity<>(headers), String.class);

            assertThat(read.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
            assertThat(setCookies(read)).as(path).noneMatch(cookie -> cookie.startsWith("XSRF-TOKEN="));
        }
    }

    @Test
    @DisplayName("A stale session cookie does not turn a public read into a 401")
    void publicReads_ignoreAnInvalidSessionCookie() {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "rw_session=not-a-valid-token");

        ResponseEntity<String> read = restTemplate.exchange(
            url("/api/v1/public/jurisdictions"), HttpMethod.GET, new HttpEntity<>(headers), String.class);

        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("Session cookie alone does not exempt a mutating request from CSRF validation")
    void sessionCookie_withoutCsrfToken_isRejectedOnMutatingRequest() {
        ResponseEntity<LoginResponse> loginResponse = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, ADMIN_PASSWORD),
            LoginResponse.class
        );
        String token = extractSessionToken(loginResponse);

        // No X-XSRF-TOKEN header, and no Authorization header — if the bearer-token-carrying
        // request were (incorrectly) resolved from this cookie, oauth2ResourceServer()'s
        // automatic CSRF exemption would let this straight through. It must not.
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "rw_session=" + token);
        ResponseEntity<String> apiResponse = restTemplate.exchange(
            url("/api/v1/auth/exit-impersonation"),
            HttpMethod.POST,
            new HttpEntity<>(headers),
            String.class
        );

        // CsrfFilter rejects with 403, but Tomcat's /error re-dispatch re-enters the (unrelated)
        // security chain as an anonymous request and the resource server's authentication entry
        // point wins the race for the final status the client sees, downgrading it to 401 — a
        // pre-existing quirk of how AccessDeniedHandlerImpl's sendError interacts with Spring
        // Boot's default error handling, orthogonal to what this test asserts. Either status
        // proves the request was rejected outright, which is what matters here.
        assertThat(apiResponse.getStatusCode()).isIn(HttpStatus.FORBIDDEN, HttpStatus.UNAUTHORIZED);
    }

    private static final String REASON = "support case 4711: customer reported a booking issue";

    static void sleepPastRevocationBoundary() {
        try {
            Thread.sleep(1100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Local-TOTP step-up token (the test profile allows unenrolled step-up). */
    private String stepUpToken(String sessionToken) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(sessionToken);
        ResponseEntity<de.makibytes.registerwerk.stepup.web.dto.StepUpResponse> r = restTemplate.exchange(
            url("/api/v1/auth/step-up"), HttpMethod.POST,
            new HttpEntity<>(java.util.Map.of("code", "123456"), h),
            de.makibytes.registerwerk.stepup.web.dto.StepUpResponse.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return r.getBody().stepUpToken();
    }

    private ImpersonateResponse startImpersonation(String adminToken, UUID entityId) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(stepUpToken(adminToken));
        ResponseEntity<ImpersonateResponse> r = restTemplate.exchange(
            url("/api/v1/impersonation"), HttpMethod.POST,
            new HttpEntity<>(java.util.Map.of("entityId", entityId, "reason", REASON), h),
            ImpersonateResponse.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return r.getBody();
    }

    private static String handoffCode(ImpersonateResponse r) {
        String frag = r.handoffUrl().substring(r.handoffUrl().indexOf("#code=") + 6);
        return frag.split("&", 2)[0];
    }

    /** Set-Cookie header carries the bearer token now — see LoginResponse's Javadoc. */
    static String extractSessionToken(ResponseEntity<?> response) {
        return extractCookieValue(response, "rw_session");
    }

    static String extractCookieValue(ResponseEntity<?> response, String name) {
        List<String> cookies = response.getHeaders().get(HttpHeaders.SET_COOKIE);
        assertThat(cookies).as("Set-Cookie header on login response").isNotNull();
        return cookies.stream()
            .filter(c -> c.startsWith(name + "="))
            .map(c -> c.substring((name + "=").length()).split(";", 2)[0])
            .findFirst()
            .orElseThrow(() -> new AssertionError("No " + name + " cookie in response: " + cookies));
    }

    static List<String> setCookies(ResponseEntity<?> response) {
        return response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE);
    }

    @Test
    @DisplayName("Wrong password returns 401")
    void wrongPassword_returns401() {
        ResponseEntity<String> response = restTemplate.postForEntity(
            url("/api/v1/public/auth/login"),
            new LoginRequest(ADMIN_EMAIL, "wrong-password"),
            String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("statement verification is public: no token, the same no-match answer for anything unknown, 400 on a bad number")
    void statementVerificationIsPublic() {
        String digest = "0x" + "ab".repeat(32);
        ResponseEntity<String> unknown = restTemplate.getForEntity(
                "/api/v1/public/register-statements/" + UUID.randomUUID() + "/verification?digest=" + digest, String.class);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unknown.getBody()).contains("\"match\":false");

        ResponseEntity<String> garbage = restTemplate.getForEntity(
                "/api/v1/public/register-statements/" + UUID.randomUUID() + "/verification?digest=not-a-digest", String.class);
        assertThat(garbage.getBody()).contains("\"match\":false");

        ResponseEntity<String> badNumber = restTemplate.getForEntity(
                "/api/v1/public/register-statements/not-a-uuid/verification?digest=" + digest, String.class);
        assertThat(badNumber.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
