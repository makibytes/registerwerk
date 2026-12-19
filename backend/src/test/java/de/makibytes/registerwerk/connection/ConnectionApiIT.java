package de.makibytes.registerwerk.connection;

import de.makibytes.registerwerk.TestJwt;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.connection.api.ConnectionGate;
import de.makibytes.registerwerk.customer.api.EntityStatus;
import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "registerwerk.connection.lookup-limit=8")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Connections between issuers and investors")
class ConnectionApiIT {

    private static final String SECRET = "integration-test-jwt-secret-long-enough-for-hs512-64-bytes-xxx!!";

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        r.add("registerwerk.auth.dev-secret", () -> SECRET);
    }

    @Autowired LegalEntityRepository entities;
    @Autowired AppUserRepository users;
    @Autowired ConnectionGate gate;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    private record Company(LegalEntity entity, AppUser user, String token) {
        UUID id() { return entity.getId(); }
    }

    private record Answer(int status, JsonNode body) {}

    private Company company(EntityType type, AppUserRole role) {
        LegalEntity e = new LegalEntity();
        e.setEntityNumber("CON-" + UUID.randomUUID().toString().substring(0, 8));
        e.setType(type);
        e.setStatus(EntityStatus.ACTIVE);
        e.setCurrentName(type + " " + e.getEntityNumber());
        e = entities.saveAndFlush(e);
        AppUser u = new AppUser();
        u.setEmail("u-" + UUID.randomUUID() + "@test.local");
        u.setRoles(Set.of(role));
        u.setLegalEntityId(e.getId());
        u.setEnabled(true);
        u = users.saveAndFlush(u);
        return new Company(e, u, TestJwt.mint(SECRET, u.getId(), false, null, e.getId(), role.name()));
    }

    private Answer call(String token, String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), response.body().isEmpty() ? null : json.readTree(response.body()));
    }

    private Answer lookup(Company issuer, String entityNumber) throws Exception {
        return call(issuer.token(), "POST", "/connections/lookup", "{\"entityNumber\":\"" + entityNumber + "\"}");
    }

    private Answer ask(Company issuer, Company investor) throws Exception {
        return call(issuer.token(), "POST", "/connections", "{\"targetEntityId\":\"" + investor.id() + "\"}");
    }

    private Answer act(Company who, String id, String action) throws Exception {
        return call(who.token(), "POST", "/connections/" + id + "/" + action, null);
    }

    @Test
    @DisplayName("lookup, request, accept and revoke; the gate follows, and every step is audited")
    void lifecycle() throws Exception {
        Company issuer = company(EntityType.ISSUER, AppUserRole.ISSUER);
        Company investor = company(EntityType.INVESTOR, AppUserRole.INVESTOR);

        Answer found = lookup(issuer, investor.entity().getEntityNumber());
        assertThat(found.status()).isEqualTo(200);
        assertThat(found.body().propertyNames()).containsExactlyInAnyOrder("entityId", "entityNumber", "name");

        Answer asked = ask(issuer, investor);
        assertThat(asked.status()).isEqualTo(201);
        String id = asked.body().get("id").asString();
        assertThat(asked.body().get("status").asString()).isEqualTo("REQUESTED");
        assertThat(ask(issuer, investor).status()).as("a second open request").isEqualTo(409);
        assertThat(gate.isAccepted(issuer.id(), investor.id())).isFalse();

        Answer incoming = call(investor.token(), "GET", "/connections/incoming", null);
        assertThat(incoming.body().get(0).get("requester").get("name").asString())
                .isEqualTo(issuer.entity().getCurrentName());

        assertThat(act(investor, id, "accept").status()).isEqualTo(200);
        assertThat(gate.isAccepted(issuer.id(), investor.id())).isTrue();
        assertThat(gate.isAccepted(investor.id(), issuer.id())).as("the gate has a direction").isFalse();
        assertThat(call(issuer.token(), "GET", "/connections/outgoing", null).body().get(0).get("status").asString())
                .isEqualTo("ACCEPTED");

        LegalEntity suspended = entities.findById(investor.id()).orElseThrow();
        suspended.setStatus(EntityStatus.SUSPENDED);
        entities.saveAndFlush(suspended);
        assertThat(gate.isAccepted(issuer.id(), investor.id())).as("fails closed for a suspended side").isFalse();
        suspended = entities.findById(investor.id()).orElseThrow();
        suspended.setStatus(EntityStatus.ACTIVE);
        entities.saveAndFlush(suspended);

        assertThat(act(issuer, id, "revoke").status()).isEqualTo(200);
        assertThat(gate.isAccepted(issuer.id(), investor.id())).isFalse();
        assertThat(act(issuer, id, "revoke").status()).isEqualTo(409);

        AppUser admin = new AppUser();
        admin.setEmail("admin-" + UUID.randomUUID() + "@test.local");
        admin.setRoles(Set.of(AppUserRole.REGISTRY_ADMIN));
        admin.setEnabled(true);
        admin = users.saveAndFlush(admin);
        String adminToken = TestJwt.mint(SECRET, admin.getId(), false, null, null, "REGISTRY_ADMIN");
        Answer all = call(adminToken, "GET", "/admin/connections", null);
        assertThat(all.status()).isEqualTo(200);
        assertThat(all.body().get("content").toString()).contains(id);
        assertThat(call(issuer.token(), "GET", "/admin/connections", null).status()).isEqualTo(403);

        assertThat(auditedEvents(UUID.fromString(id), 3))
                .containsExactlyInAnyOrder("CONNECTION_REQUESTED", "CONNECTION_ACCEPTED", "CONNECTION_REVOKED");
    }

    @Test
    @DisplayName("nobody learns about, or answers for, a company that is not theirs")
    void isolation() throws Exception {
        Company issuer = company(EntityType.ISSUER, AppUserRole.ISSUER);
        Company otherIssuer = company(EntityType.ISSUER, AppUserRole.COMPANY_ADMIN);
        Company investor = company(EntityType.INVESTOR, AppUserRole.COMPANY_ADMIN);
        Company stranger = company(EntityType.INVESTOR, AppUserRole.INVESTOR);
        Company trader = company(EntityType.ISSUER, AppUserRole.TRADER);

        assertThat(call(investor.token(), "GET", "/connections/side", null).body().toString())
                .isEqualTo("{\"canRequest\":false,\"canAnswer\":true}");
        assertThat(call(otherIssuer.token(), "GET", "/connections/side", null).body().toString())
                .isEqualTo("{\"canRequest\":true,\"canAnswer\":false}");
        assertThat(call(trader.token(), "GET", "/connections/side", null).body().toString())
                .isEqualTo("{\"canRequest\":false,\"canAnswer\":false}");

        Answer unknown = lookup(issuer, "NO-SUCH-NUMBER");
        Answer notAnInvestor = lookup(issuer, otherIssuer.entity().getEntityNumber());
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(notAnInvestor.status()).isEqualTo(404);
        assertThat(notAnInvestor.body().get("message")).isEqualTo(unknown.body().get("message"));

        assertThat(ask(issuer, investor).status()).as("not looked up").isEqualTo(404);
        Answer byEmail = call(issuer.token(), "POST", "/connections/lookup",
                "{\"email\":\"" + investor.user().getEmail().toUpperCase(java.util.Locale.ROOT) + "\"}");
        assertThat(byEmail.status()).isEqualTo(200);
        assertThat(byEmail.body().get("entityId").asString()).isEqualTo(investor.id().toString());
        assertThat(ask(otherIssuer, investor).status()).as("another issuer's lookup does not count").isEqualTo(404);
        String id = ask(issuer, investor).body().get("id").asString();

        assertThat(act(stranger, id, "accept").status()).isEqualTo(404);
        assertThat(act(otherIssuer, id, "withdraw").status()).isEqualTo(404);
        assertThat(act(issuer, id, "accept").status()).as("the issuer cannot answer itself").isEqualTo(403);
        assertThat(lookup(stranger, investor.entity().getEntityNumber()).status()).isEqualTo(403);
        assertThat(lookup(trader, investor.entity().getEntityNumber()).status()).as("a trader may not ask").isEqualTo(403);
        assertThat(call(stranger.token(), "GET", "/connections/incoming", null).body().size()).isZero();

        assertThat(act(investor, id, "decline").status()).isEqualTo(200);
        Answer again = ask(issuer, investor);
        assertThat(again.status()).as("cool-down after a refusal").isEqualTo(409);
        assertThat(again.body().get("message").asString()).contains("turned the connection down");
    }

    @Test
    @DisplayName("lookups are limited per issuer, and the misses count")
    void lookupLimit() throws Exception {
        Company issuer = company(EntityType.ISSUER, AppUserRole.ISSUER);
        Company investor = company(EntityType.INVESTOR, AppUserRole.INVESTOR);
        for (int i = 0; i < 8; i++) {
            assertThat(lookup(issuer, "GUESS-" + i).status()).isEqualTo(404);
        }
        assertThat(lookup(issuer, investor.entity().getEntityNumber()).status()).isEqualTo(429);
        assertThat(lookup(company(EntityType.ISSUER, AppUserRole.ISSUER), investor.entity().getEntityNumber()).status())
                .as("another issuer is not affected").isEqualTo(200);
    }

    /** Audit entries are written after the commit, on another thread. */
    private List<String> auditedEvents(UUID subject, int expected) throws InterruptedException {
        for (int i = 0; ; i++) {
            List<String> found = jdbc.queryForList(
                    "SELECT event_type FROM audit_event WHERE subject_id = ?", String.class, subject);
            if (found.size() >= expected || i == 100) {
                return found;
            }
            Thread.sleep(100);
        }
    }
}
