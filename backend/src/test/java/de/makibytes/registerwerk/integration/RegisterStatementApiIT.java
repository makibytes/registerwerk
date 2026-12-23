package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.auth.web.dto.LoginRequest;
import de.makibytes.registerwerk.auth.web.dto.LoginResponse;
import de.makibytes.registerwerk.customer.api.EntityStatus;
import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.deployment.api.EntryType;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A statement the registry issues is listed for staff and for its holder, and the public check confirms it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Register statement lists")
class RegisterStatementApiIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    private static final String ADMIN_EMAIL = "statement-admin@test.local";
    private static final String PASSWORD = "Sup3rSecret!";
    private static final String STAFF = "/api/v1/register-statements";
    private static final String OWN = "/api/v1/me/register-statements";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        r.add("registerwerk.auth.entra-enabled", () -> "false");
        r.add("registerwerk.auth.default-admin.email", () -> ADMIN_EMAIL);
        r.add("registerwerk.auth.default-admin.password", () -> PASSWORD);
    }

    @Autowired TestRestTemplate rest;
    @Autowired AppUserRepository users;
    @Autowired LegalEntityRepository entities;
    @Autowired AssetRepository assets;
    @Autowired AssetHolderRepository holders;
    @Autowired PasswordEncoder encoder;

    @Test
    @DisplayName("issuing on demand lists the statement for staff and holder, and its digest verifies")
    void issuedStatementIsListedAndVerifiable() {
        LegalEntity investor = entity(EntityType.INVESTOR, "Statement holder");
        UUID holderId = individualHolder(investor);
        String admin = login(ADMIN_EMAIL);
        String holder = login(user(AppUserRole.INVESTOR, investor.getId()));
        String other = login(user(AppUserRole.INVESTOR, entity(EntityType.INVESTOR, "Somebody else").getId()));

        ResponseEntity<Map> issued = exchange(admin, HttpMethod.POST, STAFF + "/holders/" + holderId + "/issue");

        assertThat(issued.getStatusCode()).isEqualTo(HttpStatus.OK);
        Object id = issued.getBody().get("id");
        Object digest = issued.getBody().get("contentDigest");
        assertThat(issued.getBody()).containsEntry("assetName", "Statement test asset")
                .containsEntry("investorName", "Statement holder").containsEntry("trigger", "ON_DEMAND")
                // No mail server in this test, so the delivery fails and the staff list says so.
                .containsEntry("deliveryStatus", "FAILED");

        assertThat(ids(admin, STAFF + "?deliveryStatus=FAILED")).contains(id);
        assertThat(ids(admin, STAFF + "?deliveryStatus=DELIVERED")).doesNotContain(id);
        assertThat(ids(admin, STAFF + "/investors/" + investor.getId())).containsExactly(id);

        Map<?, ?> own = rows(holder, OWN).getFirst();
        assertThat(own.get("id")).isEqualTo(id);
        assertThat(own.get("contentDigest")).isEqualTo(digest);
        assertThat(own.keySet()).map(Object::toString).doesNotContain("deliveryError", "investorName");
        assertThat(rows(other, OWN)).isEmpty();
        assertThat(exchange(holder, HttpMethod.GET, STAFF).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<Map> check = rest.getForEntity(
                "/api/v1/public/register-statements/" + id + "/verification?digest=" + digest, Map.class);
        assertThat(check.getBody()).containsEntry("match", true).containsEntry("trigger", "ON_DEMAND");
    }

    private UUID individualHolder(LegalEntity investor) {
        Asset asset = new Asset();
        asset.setAssetNumber("AST-" + UUID.randomUUID().toString().substring(0, 8));
        asset.setIssuerId(entity(EntityType.ISSUER, "Statement issuer").getId());
        asset.setName("Statement test asset");
        asset.setTokenStandard(TokenStandard.ERC20);
        asset.setStatus(AssetStatus.ISSUED);
        assets.saveAndFlush(asset);

        AssetHolder holder = new AssetHolder();
        holder.setAssetId(asset.getId());
        holder.setInvestorId(investor.getId());
        holder.setWalletAddress("0x" + "5a".repeat(20));
        holder.setNominalAmount(BigDecimal.TEN);
        holder.setEntryType(EntryType.INDIVIDUAL);
        return holders.saveAndFlush(holder).getId();
    }

    private LegalEntity entity(EntityType type, String name) {
        LegalEntity e = new LegalEntity();
        e.setEntityNumber("RS-" + UUID.randomUUID().toString().substring(0, 8));
        e.setType(type);
        e.setStatus(EntityStatus.ACTIVE);
        e.setCurrentName(name);
        return entities.saveAndFlush(e);
    }

    private String user(AppUserRole role, UUID entityId) {
        AppUser u = new AppUser();
        u.setEmail("u-" + UUID.randomUUID() + "@test.local");
        u.setPasswordHash(encoder.encode(PASSWORD));
        u.setRoles(Set.of(role));
        u.setLegalEntityId(entityId);
        u.setEnabled(true);
        return users.saveAndFlush(u).getEmail();
    }

    private String login(String email) {
        ResponseEntity<LoginResponse> r = rest.postForEntity("/api/v1/public/auth/login",
                new LoginRequest(email, PASSWORD), LoginResponse.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return AuthApiIT.extractSessionToken(r);
    }

    private ResponseEntity<Map> exchange(String token, HttpMethod method, String path) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return rest.exchange(path, method, new HttpEntity<>(h), Map.class);
    }

    private List<Map<?, ?>> rows(String token, String path) {
        ResponseEntity<Map> page = exchange(token, HttpMethod.GET, path);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        return ((List<?>) page.getBody().get("content")).stream().<Map<?, ?>>map(row -> (Map<?, ?>) row).toList();
    }

    private List<Object> ids(String token, String path) {
        return rows(token, path).stream().<Object>map(row -> row.get("id")).toList();
    }
}
