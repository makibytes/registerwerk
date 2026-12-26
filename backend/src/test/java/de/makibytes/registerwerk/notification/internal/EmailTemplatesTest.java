package de.makibytes.registerwerk.notification.internal;

import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.Instant;
import java.time.Clock;
import de.makibytes.registerwerk.stepup.events.ApprovalRequestEvent;
import de.makibytes.registerwerk.shared.RegisterClock;
import de.makibytes.registerwerk.asset.events.SubscriptionOrderSubmittedEvent;
import de.makibytes.registerwerk.admin.events.AdminImpersonationStartedEvent;
import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.events.AssetApprovedEvent;
import de.makibytes.registerwerk.asset.events.AssetRejectedEvent;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.BondLifecycleTransitionEvent;
import de.makibytes.registerwerk.deployment.api.BondStatus;
import de.makibytes.registerwerk.deployment.api.CouponLifecycleTransitionEvent;
import de.makibytes.registerwerk.deployment.api.CouponStatus;
import de.makibytes.registerwerk.kyc.events.KycApprovedEvent;
import de.makibytes.registerwerk.kyc.events.KycExpiringEvent;
import de.makibytes.registerwerk.kyc.events.KycRejectedEvent;
import de.makibytes.registerwerk.orgidentity.events.OrgSuspendedEvent;
import de.makibytes.registerwerk.repo.events.RepoPartyNoticeEvent;
import de.makibytes.registerwerk.trading.api.TradeExecution;
import de.makibytes.registerwerk.trading.api.TradeExecutionRepository;
import de.makibytes.registerwerk.trading.events.TradeDvpPaymentLockedEvent;
import de.makibytes.registerwerk.trading.events.TradeExecutedEvent;
import de.makibytes.registerwerk.trading.events.TradePaymentDisputedEvent;
import de.makibytes.registerwerk.trading.events.TradePaymentUnresolvedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The listeners' e-mails rendered with the templates and the template root the application uses. A listener that
 * names a template without its folder sends nothing and only logs, which a mocked {@code EmailPort} cannot show.
 */
@DisplayName("Notification e-mails render with their real templates")
class EmailTemplatesTest {

    private static final String ADMIN = "admin@example.test";

    private final SmtpEmailAdapter smtp = mock(SmtpEmailAdapter.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final LegalEntityRepository entities = mock(LegalEntityRepository.class);
    private final AssetRepository assets = mock(AssetRepository.class);
    private final TradeExecutionRepository executions = mock(TradeExecutionRepository.class);

    private final UUID entityId = UUID.randomUUID();
    private final UUID assetId = UUID.randomUUID();
    private EmailService email;

    @BeforeEach
    void setUp() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        email = new EmailService(smtp, engine, new SimpleMeterRegistry());

        AppUser admin = new AppUser();
        admin.setEmail(ADMIN);
        admin.setFullName("Ada Admin");
        admin.setRoles(EnumSet.of(AppUserRole.COMPANY_ADMIN));
        when(users.findByLegalEntityIdOrderByFullNameAscEmailAsc(entityId)).thenReturn(List.of(admin));
        LegalEntity entity = mock(LegalEntity.class);
        when(entity.getCurrentName()).thenReturn("Example Issuer AG");
        when(entities.findById(entityId)).thenReturn(Optional.of(entity));
        Asset asset = new Asset();
        asset.setIssuerId(entityId);
        asset.setName("Example Bond 2030");
        when(assets.findById(assetId)).thenReturn(Optional.of(asset));
    }

    /** The body of the last e-mail {@code action} sent; fails when it sent none. */
    private String body(Runnable action) throws Exception {
        clearInvocations(smtp);
        action.run();
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(smtp, org.mockito.Mockito.atLeastOnce()).sendHtml(eq(ADMIN), anyString(), html.capture());
        return html.getValue();
    }

    @Test
    void approvalRequestsReachTheOtherApprovers() throws Exception {
        AppUser requester = new AppUser();
        requester.setId(UUID.randomUUID());
        requester.setFullName("Rita Requester");
        AppUser approver = new AppUser();
        approver.setId(UUID.randomUUID());
        approver.setEmail(ADMIN);
        when(users.findById(requester.getId())).thenReturn(Optional.of(requester));
        when(users.findEnabledWithRole(AppUserRole.REGISTRY_ADMIN)).thenReturn(List.of(requester, approver));
        when(users.findEnabledWithRole(AppUserRole.COMPLIANCE_OFFICER)).thenReturn(List.of(approver));
        var listener = new ApprovalRequestAlertListener(users, email);

        assertThat(body(() -> listener.on(approval("CREATED", requester.getId()))))
                .contains("Rita Requester", "subscription settle");
        verify(smtp).sendHtml(anyString(), anyString(), anyString()); // one approver once, never the requester

        clearInvocations(smtp);
        listener.on(approval("APPROVED", requester.getId()));
        org.mockito.Mockito.verifyNoInteractions(smtp);
    }

    private static ApprovalRequestEvent approval(String outcome, UUID requester) {
        return new ApprovalRequestEvent(outcome, UUID.randomUUID(), requester, "REGISTRY_ADMIN", requester, null,
                "SUBSCRIPTION_SETTLE", "POST", "/api/v1/orders/x/settle", "digest", null, null);
    }

    @Test
    void aNewOrderReachesTheIssuerWithoutNamingTheInvestor() throws Exception {
        var listener = new SubscriptionOrderAlertListener(users, assets, email);
        AppUser issuer = users.findByLegalEntityIdOrderByFullNameAscEmailAsc(entityId).getFirst();
        issuer.setEnabled(true);

        assertThat(body(() -> listener.on(new SubscriptionOrderSubmittedEvent(UUID.randomUUID(), UUID.randomUUID(),
                "INVESTOR", Map.of("assetId", assetId, "requestedAmount", new java.math.BigDecimal("250.000"))))))
                .contains("Example Bond 2030", "250").doesNotContain("250.000");
    }

    @Test
    void aSupportSessionIsReportedWithoutItsReason() throws Exception {
        var listener = new SupportSessionNoticeListener(users, email,
                new RegisterClock(Clock.fixed(Instant.parse("2026-03-02T10:00:00Z"), ZoneOffset.UTC),
                        ZoneId.of("Europe/Berlin")));
        users.findByLegalEntityIdOrderByFullNameAscEmailAsc(entityId).getFirst().setEnabled(true);

        assertThat(body(() -> listener.on(new AdminImpersonationStartedEvent(UUID.randomUUID(), UUID.randomUUID(),
                "SUPPORT_AGENT", Map.of("targetEntityId", entityId.toString(), "targetEntityName", "Example Issuer AG",
                        "mode", "READ_ONLY", "expiresAt", "2026-03-02T11:00:00Z", "reason", "suspected fraud"), null))))
                .contains("Example Issuer AG", "can only read", "2 March 2026, 12:00")
                .doesNotContain("fraud");
    }

    @Test
    void assetDecisions() throws Exception {
        var listener = new AssetLifecycleNotificationListener(email, users, entities, assets);

        assertThat(body(() -> listener.on(new AssetApprovedEvent(assetId, UUID.randomUUID(), null))))
                .contains("Example Bond 2030", "Example Issuer AG");
        assertThat(body(() -> listener.on(new AssetRejectedEvent(assetId, UUID.randomUUID(), null, "ISIN missing"))))
                .contains("Example Bond 2030", "ISIN missing");
    }

    @Test
    void bondAndCouponDefaults() throws Exception {
        var listener = new BondLifecycleNotificationListener(email, users, entities, assets);

        assertThat(body(() -> listener.on(new BondLifecycleTransitionEvent(
                assetId, BondStatus.OVERDUE, BondStatus.DEFAULTED, "grace period over", List.of(), null, null))))
                .contains("Bond DEFAULTED", "Example Bond 2030", "grace period over");
        assertThat(body(() -> listener.on(new CouponLifecycleTransitionEvent(UUID.randomUUID(), assetId,
                CouponStatus.SCHEDULED, CouponStatus.OVERDUE, "not paid", null, null))))
                .contains("Coupon OVERDUE", "not paid");
    }

    @Test
    void kycDecisions() throws Exception {
        var listener = new KycNotificationListener(email, users, entities);

        assertThat(body(() -> listener.on(new KycApprovedEvent(entityId, null, "REGISTRY_ADMIN",
                Map.of("expiryDate", "2030-01-15"))))).contains("Example Issuer AG", "2030-01-15");
        assertThat(body(() -> listener.on(new KycRejectedEvent(entityId, null, "REGISTRY_ADMIN",
                Map.of("reasonCode", "DOCUMENTS_UNREADABLE"))))).contains("could not be read");
        assertThat(body(() -> listener.on(new KycExpiringEvent(entityId, null, Map.of("reason", "EXPIRED")))))
                .contains("EXPIRED", "Example Issuer AG");
    }

    @Test
    void organisationSuspensionAndRepoNotice() throws Exception {
        assertThat(body(() -> new OrgIdentityNotificationListener(email, users, entities).on(
                new OrgSuspendedEvent(UUID.randomUUID(), entityId, null, "REGISTRY_ADMIN", Map.of("reason", "court order")))))
                .contains("Example Issuer AG", "court order");
        assertThat(body(() -> new RepoNotificationListener(email, users, entities).on(
                new RepoPartyNoticeEvent(UUID.randomUUID(), List.of(entityId), "Margin call", "Deliver by noon"))))
                .contains("Deliver by noon");
    }

    @Test
    void tradeNotices() throws Exception {
        var listener = new TradingNotificationListener(email, users, entities, assets, executions);
        TradeExecution execution = mock(TradeExecution.class);
        UUID executionId = UUID.randomUUID();
        when(execution.getAssetId()).thenReturn(assetId);
        when(execution.getBuyerEntityId()).thenReturn(entityId);
        when(executions.findById(executionId)).thenReturn(Optional.of(execution));

        assertThat(body(() -> listener.on(new TradeExecutedEvent(executionId, null, "INVESTOR", UUID.randomUUID(), assetId,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, entityId, null)))).contains("Example Bond 2030", "BUY");
        assertThat(body(() -> listener.on(new TradePaymentDisputedEvent(executionId, null, "INVESTOR", "not received"))))
                .contains("Example Bond 2030", "not received");
        assertThat(body(() -> listener.on(new TradePaymentUnresolvedEvent(
                executionId, null, "SYSTEM", "TIMEOUT", null, entityId, null)))).contains("Example Bond 2030");

        // Settling on chain: the buyer pays in from a wallet, and is not told to declare a payment.
        when(execution.isOnChainSettlement()).thenReturn(true);
        assertThat(body(() -> listener.on(new TradeExecutedEvent(executionId, null, "INVESTOR", UUID.randomUUID(),
                assetId, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, entityId, null))))
                .contains("Pay in from your wallet").doesNotContain("declare your payment");
        assertThat(body(() -> listener.on(new TradeExecutedEvent(executionId, null, "INVESTOR", UUID.randomUUID(),
                assetId, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, null, entityId))))
                .contains("you deliver from your wallet");
        assertThat(body(() -> listener.on(new TradeDvpPaymentLockedEvent(executionId, "0x01", null, entityId))))
                .contains("Example Bond 2030", "buyer has paid in");
    }

    @Test
    void everyTemplateIsNamedWithItsFolder() throws IOException {
        Path templates = Path.of("src/main/resources/templates/email");
        Set<String> names;
        try (Stream<Path> files = Files.list(templates)) {
            names = files.map(f -> f.getFileName().toString()).filter(f -> f.endsWith(".html"))
                    .map(f -> f.substring(0, f.length() - ".html".length())).collect(Collectors.toSet());
        }
        Pattern referenced = Pattern.compile("\"email/([a-z0-9-]+)\"");
        List<String> wrong = new ArrayList<>();
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            for (Path source : sources.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = Files.readString(source);
                names.stream().filter(name -> code.contains('"' + name + '"'))
                        .forEach(name -> wrong.add(source.getFileName() + " names " + name + " without email/"));
                referenced.matcher(code).results().filter(match -> !names.contains(match.group(1)))
                        .forEach(match -> wrong.add(source.getFileName() + " names a missing template " + match.group(1)));
            }
        }
        assertThat(wrong).isEmpty();
    }
}
