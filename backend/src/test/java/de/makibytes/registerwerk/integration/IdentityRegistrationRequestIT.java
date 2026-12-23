package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.asset.internal.SubscriptionOrderService;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.auth.web.dto.LoginRequest;
import de.makibytes.registerwerk.auth.web.dto.LoginResponse;
import de.makibytes.registerwerk.customer.api.EntityStatus;
import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.erc3643.api.Erc3643Suite;
import de.makibytes.registerwerk.erc3643.api.Erc3643SuiteRepository;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentity;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentityRepository;
import de.makibytes.registerwerk.erc3643.internal.IdentityRegistryService;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A company asks for its wallet to be registered; the operator answers; the company sees the answer. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Identity registration requests")
class IdentityRegistrationRequestIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    private static final String ADMIN_EMAIL = "idreg-admin@test.local";
    private static final String PASSWORD = "Sup3rSecret!";
    private static final String QUEUE = "/api/v1/identity-registration-requests";
    private static final String OWN = "/api/v1/me/identity-registration-requests";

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
    @Autowired AssetDeploymentRepository deployments;
    @Autowired Erc3643SuiteRepository suites;
    @Autowired OnchainIdentityRepository identities;
    @Autowired IdentityRegistryService registryService;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;

    private Asset asset;
    private AssetDeployment deployment;
    private LegalEntity investor;
    private String investorToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        investor = newEntity(EntityType.INVESTOR);
        investorToken = login(newUser(AppUserRole.INVESTOR, investor.getId()));
        adminToken = login(ADMIN_EMAIL);
        asset = newAsset(TokenStandard.ERC3643, AssetStatus.ISSUED);
        deployment = newDeployment(asset);
    }

    @Test
    @DisplayName("a filed request reaches the operator queue and the company sees it; nobody else does")
    void filedRequestIsVisible() {
        String wallet = wallet();
        ResponseEntity<Map> filed = file(investorToken, asset.getId(), deployment.getId(), wallet);

        assertThat(filed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(filed.getBody()).containsEntry("status", "OPEN").containsEntry("walletAddress", wallet);
        assertThat(queueWallets(adminToken)).contains(wallet);
        assertThat(ownStatus(investorToken).get("requests")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .hasSize(1);

        String other = login(newUser(AppUserRole.INVESTOR, newEntity(EntityType.INVESTOR).getId()));
        assertThat((List<?>) ownStatus(other).get("requests")).isEmpty();
        assertThat(get(other, OWN, List.class).getBody()).isEmpty();
        assertThat(get(other, QUEUE, String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("an investor may read its own status but never the registry of all holders")
    void ownStatusWithoutTheFullRegistry() {
        assertThat(get(investorToken, "/api/v1/assets/" + asset.getId() + "/erc3643/" + deployment.getId()
                + "/identity-registry", String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        Map<?, ?> status = ownStatus(investorToken);
        assertThat(status.get("registryKnown")).isEqualTo(false);
        assertThat((List<?>) status.get("registrations")).isEmpty();
    }

    @Test
    @DisplayName("a request is refused for a foreign deployment, another standard, a duplicate, or no company")
    void invalidRequestsAreRefused() {
        Asset otherAsset = newAsset(TokenStandard.ERC3643, AssetStatus.ISSUED);
        assertThat(file(investorToken, otherAsset.getId(), deployment.getId(), wallet()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        Asset erc20 = newAsset(TokenStandard.ERC20, AssetStatus.ISSUED);
        assertThat(file(investorToken, erc20.getId(), newDeployment(erc20).getId(), wallet()).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(file(investorToken, asset.getId(), deployment.getId(), "not-a-wallet").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        String wallet = wallet();
        assertThat(file(investorToken, asset.getId(), deployment.getId(), wallet).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(file(investorToken, asset.getId(), deployment.getId(), wallet).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        assertThat(file(adminToken, asset.getId(), deployment.getId(), wallet()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("an asset that cannot be subscribed and is not held cannot be asked for")
    void unrelatedAssetRefused() {
        Asset draft = newAsset(TokenStandard.ERC3643, AssetStatus.DRAFT);
        assertThat(file(investorToken, draft.getId(), newDeployment(draft).getId(), wallet()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(SubscriptionOrderService.ORDERABLE_STATUSES).extracting(Enum::name)
                .containsExactlyInAnyOrder("APPROVED", "ISSUED");
    }

    @Test
    @DisplayName("a rejected request carries the operator's reason and cannot be answered twice")
    void rejection() {
        String id = (String) file(investorToken, asset.getId(), deployment.getId(), wallet()).getBody().get("id");
        String path = QUEUE + "/" + id + "/reject";

        assertThat(post(investorToken, path, Map.of("reason", "no")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(adminToken, path, Map.of("reason", " ")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(adminToken, path, Map.of("reason", "KYC is not approved yet")).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post(adminToken, path, Map.of("reason", "again")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        Map<?, ?> request = (Map<?, ?>) ((List<?>) ownStatus(investorToken).get("requests")).get(0);
        assertThat(request.get("status")).isEqualTo("REJECTED");
        assertThat(request.get("decisionReason")).isEqualTo("KYC is not approved yet");
        assertThat(audited("IDENTITY_REGISTRATION_REQUEST_REJECTED", id)).isTrue();
    }

    @Test
    @DisplayName("registering the wallet closes the request and shows the registration to its owner")
    void registrationClosesTheRequest() {
        UUID chainConfigId = chainConfigId();
        suite(deployment);
        identity(investor.getId(), chainConfigId);
        String wallet = wallet();
        String id = (String) file(investorToken, asset.getId(), deployment.getId(), wallet).getBody().get("id");

        registryService.registerInvestor(suites.findByAssetDeploymentId(deployment.getId()).orElseThrow().getId(),
                wallet, investor.getId(), chainConfigId, (short) 276, UUID.randomUUID(), "REGISTRY_ADMIN");

        Map<?, ?> status = ownStatus(investorToken);
        assertThat(status.get("registryKnown")).isEqualTo(true);
        assertThat((List<?>) status.get("registrations")).hasSize(1);
        assertThat(((Map<?, ?>) ((List<?>) status.get("requests")).get(0)).get("status")).isEqualTo("REGISTERED");
        assertThat(queueWallets(adminToken)).doesNotContain(wallet);
        assertThat(audited("IDENTITY_REGISTRATION_REQUEST_FULFILLED", id)).isTrue();
        String other = login(newUser(AppUserRole.INVESTOR, newEntity(EntityType.INVESTOR).getId()));
        assertThat((List<?>) ownStatus(other).get("registrations")).isEmpty();
        // Asking again for a wallet that is in the registry is refused.
        assertThat(file(investorToken, asset.getId(), deployment.getId(), wallet).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private boolean audited(String eventType, String requestId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE event_type = ? AND subject_id = ?::uuid",
                Integer.class, eventType, requestId) == 1;
    }

    private static String wallet() {
        return "0x" + UUID.randomUUID().toString().replace("-", "") + "00000000";
    }

    private UUID chainConfigId() {
        return jdbc.queryForObject("SELECT id FROM chain_config LIMIT 1", UUID.class);
    }

    private void suite(AssetDeployment target) {
        Erc3643Suite suite = new Erc3643Suite();
        suite.setAssetDeploymentId(target.getId());
        suite.setTokenAddress(target.getContractAddress());
        // Without a deployed registry the mirror row is written and nothing is sent on chain.
        suite.setIdentityRegistryAddress("0x-PENDING");
        suite.setIdentityRegistryStorage("0x-PENDING");
        suite.setComplianceAddress("0x-PENDING");
        suite.setClaimTopicsRegistry("0x-PENDING");
        suite.setTrustedIssuersRegistry("0x-PENDING");
        suites.saveAndFlush(suite);
    }

    private void identity(UUID entityId, UUID chainConfigId) {
        OnchainIdentity identity = new OnchainIdentity();
        identity.setLegalEntityId(entityId);
        identity.setChainConfigId(chainConfigId);
        identity.setIdentityAddress("0x" + "ab".repeat(20));
        identity.setDeployedAt(java.time.Instant.now());
        identities.saveAndFlush(identity);
    }

    private LegalEntity newEntity(EntityType type) {
        LegalEntity e = new LegalEntity();
        e.setEntityNumber("IDR-" + UUID.randomUUID().toString().substring(0, 8));
        e.setType(type);
        e.setStatus(EntityStatus.ACTIVE);
        e.setCurrentName("Identity request test company");
        return entities.saveAndFlush(e);
    }

    private Asset newAsset(TokenStandard standard, AssetStatus status) {
        Asset a = new Asset();
        a.setAssetNumber("AST-" + UUID.randomUUID().toString().substring(0, 8));
        a.setIssuerId(newEntity(EntityType.ISSUER).getId());
        a.setName("Identity request test asset");
        a.setTokenStandard(standard);
        a.setStatus(status);
        return assets.saveAndFlush(a);
    }

    private AssetDeployment newDeployment(Asset of) {
        AssetDeployment d = new AssetDeployment();
        d.setAssetId(of.getId());
        d.setChain(Chain.ETHEREUM);
        d.setNetwork(Network.TESTNET);
        d.setContractAddress(wallet().substring(0, 42));
        d.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        return deployments.saveAndFlush(d);
    }

    private String newUser(AppUserRole role, UUID entityId) {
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

    private <T> ResponseEntity<T> get(String token, String path, Class<T> type) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(h), type);
    }

    private ResponseEntity<Map> post(String token, String path, Object body) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
    }

    private ResponseEntity<Map> file(String token, UUID assetId, UUID deploymentId, String wallet) {
        return post(token, OWN, Map.of("assetId", assetId, "deploymentId", deploymentId, "walletAddress", wallet));
    }

    private Map<?, ?> ownStatus(String token) {
        return get(token, "/api/v1/me/identity-status?assetId=" + asset.getId()
                + "&deploymentId=" + deployment.getId(), Map.class).getBody();
    }

    private List<String> queueWallets(String token) {
        Map<?, ?> page = get(token, QUEUE + "?size=200", Map.class).getBody();
        return ((List<?>) page.get("content")).stream()
                .map(row -> (String) ((Map<?, ?>) row).get("walletAddress"))
                .toList();
    }
}
