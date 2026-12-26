package de.makibytes.registerwerk.bootstrap;

import org.springframework.beans.factory.annotation.Value;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.BondStatus;
import de.makibytes.registerwerk.deployment.api.DayCountConvention;
import de.makibytes.registerwerk.deployment.api.GasSponsorshipPolicy;
import de.makibytes.registerwerk.deployment.api.GasSponsorshipPolicyRepository;
import de.makibytes.registerwerk.deployment.api.PaymentFrequency;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.dora.api.IctIncident;
import de.makibytes.registerwerk.dora.api.IctIncidentRepository;
import de.makibytes.registerwerk.dora.api.ThirdPartyProvider;
import de.makibytes.registerwerk.dora.api.ThirdPartyProviderRepository;
import de.makibytes.registerwerk.dora.api.ResilienceTest;
import de.makibytes.registerwerk.dora.api.ResilienceTestRepository;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.RpcNode;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.asset.api.*;
import de.makibytes.registerwerk.auth.api.*;
import de.makibytes.registerwerk.customer.api.*;
import de.makibytes.registerwerk.kyc.api.*;
import de.makibytes.registerwerk.chain.api.*;
import de.makibytes.registerwerk.trading.api.*;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.trading.api.TradeListingRepository;
import de.makibytes.registerwerk.trading.api.TradeExecutionRepository;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.RpcNodeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@ConditionalOnProperty(name = "registerwerk.seed-demo-data", havingValue = "true")
public class DemoDataSeeder implements ApplicationRunner, Ordered, de.makibytes.registerwerk.shared.DemoOnly {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    /**
     * Runs before {@link EcosystemDemoDataSeeder}, which looks up the companies and
     * users seeded here by entity number / email.
     */
    @Override
    public int getOrder() {
        return 0;
    }

    private record NodeDef(String chainIdentifier, String url, String label, boolean enabled) {}

    @org.springframework.beans.factory.annotation.Value("${registerwerk.chains.canton.devnet.ledger-api-url:}")
    private String cantonDevnetLedgerUrl;

    private final LegalEntityRepository entities;
    private final AppUserRepository users;
    private final AssetRepository assets;
    private final AssetDeploymentRepository deployments;
    private final AssetHolderRepository holders;
    private final TradeListingRepository listings;
    private final TradeExecutionRepository executions;
    private final ChainConfigRepository chainConfigs;
    private final RpcNodeRepository rpcNodes;
    private final GasSponsorshipPolicyRepository gasSponsorshipPolicies;
    private final TokenTransferRepository tokenTransfers;
    private final IctIncidentRepository ictIncidents;
    private final ThirdPartyProviderRepository thirdPartyProviders;
    private final ResilienceTestRepository resilienceTests;
    private final PasswordEncoder encoder;
    private final de.makibytes.registerwerk.stepup.api.TotpSecrets totpSecrets;
    private final KycDocumentRepository kycDocuments;
    private final KycDocumentContentRepository kycDocumentContents;
    private final KycJurisdictionApprovalRepository kycJurisdictionApprovals;
    private final HolderBlockRepository holderBlocks;
    private final AssetBondTermsRepository bondTerms;

    // ── chaincache demo node config ─────────────────────────────────────────
    // Extracted from what used to be hardcoded literals in syncChaincacheDemoNode() so a second
    // chaincache workload (see docker-compose.yml's chaincache-base service) is configuration,
    // not another code path — see this constructor's javadoc.
    private final String chaincacheDemoChainIdentifier;
    private final String chaincacheDemoUrl;
    private final String chaincacheDemoLabel;
    private final String chaincacheDemoManagementUrl;
    private final String chaincacheDemoRemoteChainKey;
    private final boolean chaincacheEnabled;

    /** Fixed Base32 TOTP secret shared by every demo-seeded operator user (never used in
     *  production — DefaultAdminSeeder's own admin is never enrolled by this class). Lets a
     *  developer compute a live 6-digit code via
     *  {@code StepUpTokenIssuer.generateTotp(DEMO_TOTP_SECRET, Instant.now().getEpochSecond()/30)}
     *  or add it to any authenticator app, so the step-up + dual-control (4-eyes) flows —
     *  holder blocks, force ops, ASSET_TOKEN_ADMIN grants, corporate-action settlement — are
     *  actually exercisable in demo mode instead of being silently unreachable
     *  (see ProductionReadinessCheck.checkDualControlAvailability). */
    private static final String DEMO_TOTP_SECRET = "JBSWY3DPEHPK3PXP";

    /** 5A-01: seeded live listings offer the no-cash-leg instant path only while the demo property is on. */
    @Value("${registerwerk.trading.demo-instant-settlement:false}")
    private boolean demoInstantSettlement;

    public DemoDataSeeder(
            LegalEntityRepository entities,
            AppUserRepository users,
            AssetRepository assets,
            AssetDeploymentRepository deployments,
            AssetHolderRepository holders,
            TradeListingRepository listings,
            TradeExecutionRepository executions,
            ChainConfigRepository chainConfigs,
            RpcNodeRepository rpcNodes,
            GasSponsorshipPolicyRepository gasSponsorshipPolicies,
            TokenTransferRepository tokenTransfers,
            IctIncidentRepository ictIncidents,
            ThirdPartyProviderRepository thirdPartyProviders,
            ResilienceTestRepository resilienceTests,
            PasswordEncoder encoder,
            de.makibytes.registerwerk.stepup.api.TotpSecrets totpSecrets,
            KycDocumentRepository kycDocuments,
            KycDocumentContentRepository kycDocumentContents,
            KycJurisdictionApprovalRepository kycJurisdictionApprovals,
            HolderBlockRepository holderBlocks,
            AssetBondTermsRepository bondTerms,
            @Value("${registerwerk.chaincache.enabled:false}") boolean chaincacheEnabled,
            @Value("${registerwerk.chaincache.demo.chain-identifier:ETHEREUM_SEPOLIA}") String chaincacheDemoChainIdentifier,
            @Value("${registerwerk.chaincache.demo.url:http://chaincache-sepolia:8080/sepolia/rpc}") String chaincacheDemoUrl,
            @Value("${registerwerk.chaincache.demo.label:chaincache (anvil)}") String chaincacheDemoLabel,
            @Value("${registerwerk.chaincache.demo.management-url:http://chaincache-sepolia:8080}") String chaincacheDemoManagementUrl,
            @Value("${registerwerk.chaincache.demo.remote-chain-key:sepolia}") String chaincacheDemoRemoteChainKey) {
        this.entities = entities;
        this.users = users;
        this.assets = assets;
        this.deployments = deployments;
        this.holders = holders;
        this.listings = listings;
        this.executions = executions;
        this.chainConfigs = chainConfigs;
        this.rpcNodes = rpcNodes;
        this.gasSponsorshipPolicies = gasSponsorshipPolicies;
        this.tokenTransfers = tokenTransfers;
        this.ictIncidents = ictIncidents;
        this.thirdPartyProviders = thirdPartyProviders;
        this.resilienceTests = resilienceTests;
        this.encoder = encoder;
        this.totpSecrets = totpSecrets;
        this.kycDocuments = kycDocuments;
        this.kycDocumentContents = kycDocumentContents;
        this.kycJurisdictionApprovals = kycJurisdictionApprovals;
        this.holderBlocks = holderBlocks;
        this.bondTerms = bondTerms;
        this.chaincacheEnabled = chaincacheEnabled;
        this.chaincacheDemoChainIdentifier = chaincacheDemoChainIdentifier;
        this.chaincacheDemoUrl = chaincacheDemoUrl;
        this.chaincacheDemoLabel = chaincacheDemoLabel;
        this.chaincacheDemoManagementUrl = chaincacheDemoManagementUrl;
        this.chaincacheDemoRemoteChainKey = chaincacheDemoRemoteChainKey;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        syncPublicNodes();
        syncChaincacheDemoNode(chaincacheDemoChainIdentifier, chaincacheDemoUrl, chaincacheDemoLabel,
                chaincacheDemoManagementUrl, chaincacheDemoRemoteChainKey, chaincacheEnabled);
        // The second chaincache workload (docker-compose.yml's chaincache-base service, fronting
        // real public Base Sepolia RPC providers — TAG_BASED finality, required-provider-agreement
        // 2) is started alongside the local workload when Chaincache is enabled: a genuine
        // TAG_BASED comparison next to the local DEPTH_BASED devnet above, not just a second copy
        // of the same finality model. Unlike the sepolia node, this one is not @Value-overridable —
        // BASE_SEPOLIA's three direct-RPC nodes below (syncPublicNodes) are hardcoded literals too,
        // and a second full set of externalized properties for one fixed demo chain would be
        // over-engineering a seeder that already has no config surface for its other 40+ nodes.
        syncChaincacheDemoNode("BASE_SEPOLIA", "http://chaincache-base:8080/base/rpc", "chaincache (Base Sepolia)",
                "http://chaincache-base:8080", "base", chaincacheEnabled);

        if (entities.findByEntityNumber("DEMO-MC-001").isPresent()) {
            if (hasCompleteDemoEntityBaseline()) {
                reconcileEvmProductCatalog();
                log.info("Demo business data already present — synced nodes and reconciled EVM product catalog");
            } else {
                log.warn("Demo business data is incomplete — synced nodes but skipped additive product reconciliation");
            }
            return;
        }

        log.info("Seeding demo data…");

        // ── Operator users ───────────────────────────────────────────────────
        // DefaultAdminSeeder only ever seeds ONE REGISTRY_ADMIN (from DEFAULT_ADMIN_EMAIL/
        // _PASSWORD), and nothing enrols TOTP for it. Per
        // auth.internal.ProductionReadinessCheck.checkDualControlAvailability, every 4-eyes
        // (Vieraugenprinzip) action — holder blocks, forced transfer/approve/burn,
        // ASSET_TOKEN_ADMIN grants, corporate-action settlement, wallet export/delete, dApp
        // approval — needs a SECOND, distinct, TOTP-enrolled, enabled REGISTRY_ADMIN, or it is
        // silently unreachable. Seed one here (plus a COMPLIANCE_OFFICER and an AUDIT user, for
        // the compliance queue and read-only audit roles) so the whole step-up surface is
        // actually demoable, not just present in code.
        AppUser dualControlAdmin = operatorUser("dual-control.admin@registerwerk-demo.internal",
                "Registry Admin (2nd approver)", AppUserRole.REGISTRY_ADMIN);
        operatorUser("compliance.officer@registerwerk-demo.internal",
                "Compliance Officer (Demo)", AppUserRole.COMPLIANCE_OFFICER);
        operatorUser("audit@registerwerk-demo.internal",
                "Audit (Demo, read-only)", AppUserRole.AUDIT);

        // ── Companies ────────────────────────────────────────────────────────

        LegalEntity musterhafen = entity("DEMO-MC-001", "Musterhafen Capital AG",
                EntityType.ISSUER, "529900T8BM49AURSDO55", "HRB 12345 B",
                LocalDate.of(2008, 3, 14));

        LegalEntity abendmuster = entity("DEMO-AF-001", "Abendmuster Finance GmbH",
                EntityType.ISSUER, "391200XXJH3KFGH78210", "HRB 67890 M",
                LocalDate.of(2015, 7, 1));

        LegalEntity nirgendbank = entity("DEMO-NI-001", "Nirgendbank Invest AG",
                EntityType.INVESTOR, "529900W18LQJJN6SJ336", "HRB 11111 B",
                LocalDate.of(2001, 1, 15));

        LegalEntity rheinmuster = entity("DEMO-RK-001", "Rheinmuster Kapital GmbH",
                EntityType.INVESTOR, "529900QJE5G0YX1JA741", "HRB 22222 K",
                LocalDate.of(1998, 6, 20));

        LegalEntity elbmuster = entity("DEMO-EA-001", "Elbmuster Asset Partners GmbH",
                EntityType.INVESTOR, "529900HNOAA1KXQJUQ27", "HRB 33333 H",
                LocalDate.of(2011, 4, 3));

        LegalEntity fantasiaDigital = entity("DEMO-FD-001", "Fantasia Digital Fonds AG",
                EntityType.INVESTOR, "5299001QLSJPNRVTPW90", "HRB 44444 F",
                LocalDate.of(2019, 2, 28));

        LegalEntity wunschland = entity("DEMO-WI-001", "Wunschland Invest GmbH",
                EntityType.INVESTOR, "529900HBC3QRQHZ6QF57", "HRB 55555 S",
                LocalDate.of(2005, 9, 12));

        // A relationship manager with one client, so that the "My Clients" screen shows something.
        nirgendbank.setAssignedRelationshipManagerId(operatorUser("relationship.manager@registerwerk-demo.internal",
                "Relationship Manager (Demo)", AppUserRole.RELATIONSHIP_MANAGER).getId());
        entities.save(nirgendbank);

        // ── KYC baseline (documents + jurisdiction approval) per company ─────
        // Every entity above is created with kycStatus=APPROVED but — until now — zero
        // supporting KycDocuments, which made the KYC checklist / Registerauszug eligibility
        // machinery untestable in demo mode. Seed a representative (not exhaustive) document
        // set plus one DE_EWPG jurisdiction approval per company; all seven were incorporated
        // in Germany (registrationCountry="DE" — see entity()).
        java.util.UUID complianceOfficerId = users.findByEmailIgnoreCase("compliance.officer@registerwerk-demo.internal")
                .map(AppUser::getId).orElse(null);
        for (LegalEntity e : List.of(musterhafen, abendmuster, nirgendbank, rheinmuster, elbmuster, fantasiaDigital, wunschland)) {
            seedKycBasics(e, complianceOfficerId);
        }

        // ── Users ────────────────────────────────────────────────────────────
        // Issuer-company admins additionally carry ISSUER (backs the AssetController
        // `hasAnyRole('REGISTRY_ADMIN','ISSUER','COMPANY_ADMIN')` check explicitly rather than
        // relying solely on the COMPANY_ADMIN carve-out, and gives
        // SecurityUtils.primaryRole(auth, "ISSUER") in IssuerTokenController a real role to
        // report). Investor-company trader users additionally carry INVESTOR: without it,
        // nobody at any investor company can pass InvestmentController's
        // `hasAnyRole('INVESTOR','REGISTRY_ADMIN')` class-level check — COMPANY_ADMIN is
        // deliberately NOT in that allowlist (see trading/web/InvestmentController.java and the
        // customer frontend's matching WorkspaceService.ELIGIBILITY map) — so the entire
        // Investor workspace / "My Investments" screen was unreachable by any seeded user.

        issuerAdminWithTotp("heinz.weber@musterhafen-capital.example", "Heinz Weber",
                Set.of(AppUserRole.COMPANY_ADMIN, AppUserRole.ISSUER), musterhafen.getId());
        user("anna.schreiber@musterhafen-capital.example", "Anna Schreiber",
                AppUserRole.TRADER, musterhafen.getId());

        issuerAdminWithTotp("thomas.bauer@abendmuster-finance.example", "Thomas Bauer",
                Set.of(AppUserRole.COMPANY_ADMIN, AppUserRole.ISSUER), abendmuster.getId());
        user("lisa.hoffmann@abendmuster-finance.example", "Lisa Hoffmann",
                AppUserRole.TRADER, abendmuster.getId());

        user("stefan.koch@nirgendbank-invest.example", "Stefan Koch",
                AppUserRole.COMPANY_ADMIN, nirgendbank.getId());
        userWithRoles("maria.braun@nirgendbank-invest.example", "Maria Braun",
                Set.of(AppUserRole.TRADER, AppUserRole.INVESTOR), nirgendbank.getId());

        user("klaus.fischer@rheinmuster-kapital.example", "Klaus Fischer",
                AppUserRole.COMPANY_ADMIN, rheinmuster.getId());
        userWithRoles("sabine.mueller@rheinmuster-kapital.example", "Sabine Müller",
                Set.of(AppUserRole.TRADER, AppUserRole.INVESTOR), rheinmuster.getId());

        user("juergen.wagner@elbmuster-asset.example", "Jürgen Wagner",
                AppUserRole.COMPANY_ADMIN, elbmuster.getId());
        userWithRoles("petra.zimmermann@elbmuster-asset.example", "Petra Zimmermann",
                Set.of(AppUserRole.TRADER, AppUserRole.INVESTOR), elbmuster.getId());

        user("christoph.hartmann@fantasia-fonds.example", "Christoph Hartmann",
                AppUserRole.COMPANY_ADMIN, fantasiaDigital.getId());
        userWithRoles("sandra.richter@fantasia-fonds.example", "Sandra Richter",
                Set.of(AppUserRole.TRADER, AppUserRole.INVESTOR), fantasiaDigital.getId());

        user("bernd.lange@wunschland-invest.example", "Bernd Lange",
                AppUserRole.COMPANY_ADMIN, wunschland.getId());
        userWithRoles("ute.koenig@wunschland-invest.example", "Ute König",
                Set.of(AppUserRole.TRADER, AppUserRole.INVESTOR), wunschland.getId());

        // ── Assets ───────────────────────────────────────────────────────────

        // Issued bond (end-of-lifecycle, fully distributed)
        Asset greenBond = asset("DEMO-BOND-MC-001",
                "Musterhafen Green Bond 2024",
                "DE000A3H2XK1",
                musterhafen.getId(),
                TokenStandard.ERC20,
                AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "BOND",
                        "currency", "EUR",
                        "nominalValue", 1000,
                        "totalSupply", 10000,
                        "maturityDate", "2029-12-31",
                        "interestRate", 4.5,
                        "description", "Green bond financing renewable energy projects in Germany and Austria"
                ));

        AssetDeployment greenBondDeploy = deployment(greenBond.getId(),
                Chain.ETHEREUM, Network.TESTNET,
                "0x4A2bE89cF7db5e2d698Da900Bd6e3DeC83B7cF11",
                "0x7a3f5bc99e1d38a7406db4e8c1db7e3a4e2d1c0b9a3f5e7d2c4b6a8e0f1d3c5",
                daysAgo(180));

        // Issued equity (ERC-3643 with compliance, being managed)
        Asset equityToken = asset("DEMO-EQ-MC-001",
                "Musterhafen Digital Equity Series A",
                "DE000A3H2XL9",
                musterhafen.getId(),
                TokenStandard.ERC3643,
                AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG,
                OnchainLevel.CONTROL,
                Map.of(
                        "assetType", "EQUITY",
                        "currency", "EUR",
                        "nominalValue", 100,
                        "totalSupply", 50000,
                        "description", "Tokenized equity of Musterhafen Capital AG — Series A preferred shares"
                ));

        AssetDeployment equityDeploy = deployment(equityToken.getId(),
                Chain.ETHEREUM, Network.TESTNET,
                "0x9C3dF55A7cE1b86B5dFe3b3E1c2A4B6D8F0E2A4C",
                "0x3b9c7d1f5e2a4b6c8d0e2f4a6b8c0d2e4f6a8b0c2d4e6f8a0b2c4d6e8f0a2b4",
                daysAgo(120));

        // Issued fund (Abendmuster, SPL on Solana)
        Asset solarFund = asset("DEMO-FUND-AF-001",
                "Abendmuster Solar Infrastructure Fund",
                "DE000A3H9PL0",
                abendmuster.getId(),
                TokenStandard.SPL,
                AssetStatus.ISSUED,
                Jurisdiction.LU_CSSF,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "FUND",
                        "currency", "EUR",
                        "navPerToken", 98.50,
                        "totalSupply", 100000,
                        "description", "Open-ended fund investing in utility-scale solar projects across Europe"
                ));

        AssetDeployment solarFundDeploy = deployment(solarFund.getId(),
                Chain.SOLANA, Network.TESTNET,
                "7xKwRtH3mPqVn9dBcF2eYsZ5oLjA4uNgTiXp8vQwE6M",
                "5Jkm3PqR8tNvXcF2eYsZ9oLjA4uNgTiXp8vQwE6MnB7wKxY1dHrC4sFtJgVzPq",
                daysAgo(90));

        // Issued infrastructure note (Abendmuster, ERC20, active settlement in progress)
        Asset infraNote = asset("DEMO-NOTE-AF-001",
                "Abendmuster Infrastructure Note 2025-I",
                "DE000A3H9PM8",
                abendmuster.getId(),
                TokenStandard.ERC20,
                AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "NOTE",
                        "currency", "EUR",
                        "nominalValue", 500,
                        "totalSupply", 40000,
                        "maturityDate", "2028-06-30",
                        "interestRate", 5.25,
                        "description", "Senior secured note backed by infrastructure assets — first tranche"
                ));

        AssetDeployment infraNoteDeploy = deployment(infraNote.getId(),
                Chain.ETHEREUM, Network.TESTNET,
                "0xB7cF22A4C8D9E1F3A5B7C9D0E2F4A6B8C0D2E4F6",
                "0x1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2",
                daysAgo(30));

        Asset uniqueNote = asset("DEMO-NFT-MC-001",
                "Musterhafen Unique Asset Notes",
                "DE000A3H2XR8",
                musterhafen.getId(), TokenStandard.ERC721, AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG, OnchainLevel.SIMPLE,
                Map.of("assetType", "NOTE", "currency", "EUR", "totalSupply", 5,
                        "description", "Five individually identifiable asset-backed notes demonstrating ERC-721"));
        deployment(uniqueNote.getId(), Chain.ETHEREUM, Network.TESTNET,
                "0x1111111111111111111111111111111111111111", "0x" + "11".repeat(32), daysAgo(20));

        Asset maturityNote = asset("DEMO-SFT-MC-001",
                "Musterhafen Maturity Notes 2030/31",
                "DE000A3H2XS6",
                musterhafen.getId(), TokenStandard.ERC3525, AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG, OnchainLevel.CONTROL,
                Map.of("assetType", "BOND", "currency", "EUR", "totalSupply", 750000,
                        "description", "Semi-fungible positions grouped into maturity slots using ERC-3525"));
        deployment(maturityNote.getId(), Chain.ETHEREUM, Network.TESTNET,
                "0x2222222222222222222222222222222222222222", "0x" + "22".repeat(32), daysAgo(18));

        Asset liquidityFund = asset("DEMO-VAULT-AF-001",
                "Abendmuster Registerwerk Liquidity Fund",
                "DE000A3H9PP1",
                abendmuster.getId(), TokenStandard.ERC4626, AssetStatus.ISSUED,
                Jurisdiction.LU_CSSF, OnchainLevel.SIMPLE,
                Map.of("assetType", "FUND", "currency", "EUR", "navPerToken", 1.0,
                        "description", "Synchronous tokenized liquidity fund demonstrating ERC-4626 deposits and redemptions"));
        deployment(liquidityFund.getId(), Chain.ETHEREUM, Network.TESTNET,
                "0x3333333333333333333333333333333333333333", "0x" + "33".repeat(32), daysAgo(15));

        Asset privateCreditFund = asset("DEMO-VAULT-AF-002",
                "Abendmuster Private Credit Fund",
                "DE000A3H9PQ9",
                abendmuster.getId(), TokenStandard.ERC7540, AssetStatus.ISSUED,
                Jurisdiction.LU_CSSF, OnchainLevel.CONTROL,
                Map.of("assetType", "FUND", "currency", "EUR", "navPerToken", 1.025,
                        "description", "Asynchronous fund with operator-reviewed request settlement using ERC-7540"));
        deployment(privateCreditFund.getId(), Chain.ETHEREUM, Network.TESTNET,
                "0x4444444444444444444444444444444444444444", "0x" + "44".repeat(32), daysAgo(12));

        // Issued semi-fungible bond on Starknet (Cairo ERC-3525 — slot+value)
        Asset starknetBond = asset("DEMO-BOND-MC-003",
                "Musterhafen Starknet Note 2026",
                "DE000A3H2XP2",
                musterhafen.getId(),
                TokenStandard.STARKNET_ERC3525,
                AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "NOTE",
                        "currency", "EUR",
                        "nominalValue", 1000,
                        "totalSupply", 8000,
                        "maturityDate", "2030-09-30",
                        "interestRate", 4.9,
                        "description", "Semi-fungible note (Cairo ERC-3525) demonstrating slot+value positions on Starknet"
                ));

        deployment(starknetBond.getId(),
                Chain.STARKNET, Network.TESTNET,
                "0x04a2be89cf7db5e2d698da900bd6e3dec83b7cf11a2be89cf7db5e2d698da90",
                "0x07a3f5bc99e1d38a7406db4e8c1db7e3a4e2d1c0b9a3f5e7d2c4b6a8e0f1d3c5",
                daysAgo(45));

        // Issued Soroban RWA token on Stellar
        Asset stellarNote = asset("DEMO-NOTE-AF-002",
                "Abendmuster Stellar Trade Note",
                "DE000A3H9PN6",
                abendmuster.getId(),
                TokenStandard.SOROBAN_RWA,
                AssetStatus.ISSUED,
                Jurisdiction.LU_CSSF,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "NOTE",
                        "currency", "EUR",
                        "nominalValue", 250,
                        "totalSupply", 20000,
                        "maturityDate", "2027-12-31",
                        "interestRate", 3.8,
                        "description", "Short-dated trade-finance note issued as a Soroban RWA token on Stellar"
                ));

        deployment(stellarNote.getId(),
                Chain.STELLAR, Network.TESTNET,
                "CAC6W5WVRQQ22WKA2R6YCMH5DS25IEJF7HQSDOHOZC66NTPTTWUFMCMS",
                "3b9c7d1f5e2a4b6c8d0e2f4a6b8c0d2e4f6a8b0c2d4e6f8a0b2c4d6e8f0a2b4c",
                daysAgo(60));

        // Issued fixed-rate bond using Registerwerk's custom Canton Daml lifecycle template.
        Asset cantonBond = asset("DEMO-BOND-MC-004",
                "Musterhafen Canton Institutional Bond",
                "DE000A3H2XQ0",
                musterhafen.getId(),
                TokenStandard.DAML_BOND_FIXED,
                AssetStatus.ISSUED,
                Jurisdiction.LI_TVTG,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "BOND",
                        "currency", "EUR",
                        "nominalValue", 5000,
                        "totalSupply", 4000,
                        "maturityDate", "2033-06-30",
                        "interestRate", 4.2,
                        "description", "Institutional fixed-rate bond lifecycle recorded with Registerwerk Daml on Canton — payment integration remains deployment-specific"
                ));

        deployment(cantonBond.getId(),
                Chain.CANTON, Network.TESTNET,
                // An instrument address (registry party # asset id); no such instrument exists on a participant.
                "RegisterwerkDemo::1220a3f5bc99e1d38a7406db4e8c1db7e3a4e2d1c0b9a3f5e7d2c4b6a8e0f1d3c5#"
                        + cantonBond.getId(),
                "1220a3f5bc99e1d38a7406db4e8c1db7e3a4e2d1c0b9a3f5e7d2c4b6a8e0f1d3c5",
                daysAgo(75));
        seedCantonBondTerms(cantonBond.getId());

        // Asset pending approval (in review, no deployment yet)
        Asset infraBond2025 = asset("DEMO-BOND-MC-002",
                "Musterhafen Infrastructure Bond 2025",
                "DE000A3H2XN5",
                musterhafen.getId(),
                TokenStandard.ERC20,
                AssetStatus.PENDING_APPROVAL,
                Jurisdiction.DE_EWPG,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "BOND",
                        "currency", "EUR",
                        "nominalValue", 1000,
                        "totalSupply", 25000,
                        "maturityDate", "2032-03-31",
                        "interestRate", 5.75,
                        "description", "Bond financing motorway and rail infrastructure in southern Germany — BaFin registration in progress"
                ));

        // Draft asset (early stage, not yet submitted)
        Asset commodityToken = asset("DEMO-COMM-AF-001",
                "Abendmuster Commodity Access Token",
                null,
                abendmuster.getId(),
                TokenStandard.ERC1155,
                AssetStatus.ISSUED,
                Jurisdiction.LI_TVTG,
                OnchainLevel.SIMPLE,
                Map.of(
                        "assetType", "COMMODITY",
                        "currency", "EUR",
                        "totalSupply", 1500,
                        "description", "Multi-class commodity exposure token demonstrating ERC-1155 tranches"
                ));
        deployment(commodityToken.getId(), Chain.ETHEREUM, Network.TESTNET,
                "0x5555555555555555555555555555555555555555", "0x" + "55".repeat(32), daysAgo(10));

        // Confidential ERC-20 (showcase of Zama fhEVM)
        Asset confEquity = asset("DEMO-CONF-MC-001",
                "Musterhafen Confidential Equity Token",
                null,
                musterhafen.getId(),
                TokenStandard.CONF_ERC20,
                AssetStatus.ISSUED,
                Jurisdiction.DE_EWPG,
                OnchainLevel.CONTROL,
                Map.of(
                        "assetType", "EQUITY",
                        "currency", "EUR",
                        "totalSupply", 5000,
                        "description", "Confidential equity token using Zama fhEVM — balances are encrypted on-chain"
                ));

        AssetDeployment confEquityDeploy = deployment(confEquity.getId(),
                Chain.ETHEREUM, Network.TESTNET,
                "0xc8dE33b5d9F1E2A4b6C8D0E2f4a6B8c0d2E4F6A8",
                "0x9f8e7d6c5b4a3f2e1d0c9b8a7f6e5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a9f8",
                daysAgo(45));

        // ── Holders ──────────────────────────────────────────────────────────

        holder(uniqueNote.getId(), nirgendbank.getId(),
                "0x1111111111111111111111111111111111111111", "0x" + "61".repeat(32), bd("1"), daysAgo(19));
        holder(commodityToken.getId(), rheinmuster.getId(),
                "0x2222222222222222222222222222222222222222", "0x" + "62".repeat(32), bd("200"), daysAgo(9));
        holder(maturityNote.getId(), nirgendbank.getId(),
                "0x3333333333333333333333333333333333333333", "0x" + "63".repeat(32), bd("50000"), daysAgo(17));
        holder(liquidityFund.getId(), abendmuster.getId(),
                "0x4444444444444444444444444444444444444444", "0x" + "64".repeat(32), bd("100000"), daysAgo(14));
        holder(privateCreditFund.getId(), fantasiaDigital.getId(),
                "0x5555555555555555555555555555555555555555", "0x" + "65".repeat(32), bd("75000"), daysAgo(11));

        // Musterhafen Green Bond holders
        AssetHolder gbNirgendbank = holder(greenBond.getId(), nirgendbank.getId(),
                "0x1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B",
                "0xd4a5e6f7d8c9b0a1e2f3d4c5b6a7e8f9d0c1b2a3",
                bd("5000"), daysAgo(175));

        AssetHolder gbRheinmuster = holder(greenBond.getId(), rheinmuster.getId(),
                "0x2B3C4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C",
                "0xe5b6f7a8e9c0d1b2f3e4d5c6b7a8f9e0d1c2b3a4",
                bd("3000"), daysAgo(175));

        AssetHolder gbAbendmuster = holder(greenBond.getId(), abendmuster.getId(),
                "0x3C4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D",
                "0xf6c7a8b9f0d1e2c3a4f5e6d7c8b9a0f1e2d3c4b5",
                bd("2000"), daysAgo(170));

        // Musterhafen Equity Token holders
        AssetHolder eqElbe = holder(equityToken.getId(), elbmuster.getId(),
                "0x4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D3E",
                "0xa7d8b9c0a1e2f3d4b5c6a7d8e9f0a1b2c3d4e5f6",
                bd("10000"), daysAgo(115));
        // One individual entry, so the demo has a holder the register sends statements to (§19 eWpG).
        equityToken.setEntryType(de.makibytes.registerwerk.deployment.api.EntryType.MIXED);
        assets.save(equityToken);
        eqElbe.setEntryType(de.makibytes.registerwerk.deployment.api.EntryType.INDIVIDUAL);
        eqElbe.setHolderReference("RW-DEMO0001-0001");
        holders.save(eqElbe);

        AssetHolder eqFantasia = holder(equityToken.getId(), fantasiaDigital.getId(),
                "0x5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D3E4F",
                "0xb8e9c0d1b2f3a4e5c6d7b8e9f0a1b2c3d4e5f6a7",
                bd("8000"), daysAgo(115));

        AssetHolder eqWunschland = holder(equityToken.getId(), wunschland.getId(),
                "0x6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D3E4F5A",
                "0xc9f0d1e2c3a4b5f6d7e8c9f0a1b2c3d4e5f6a7b8",
                bd("12000"), daysAgo(118));

        // Abendmuster Solar Fund holders
        AssetHolder sfNirgendbank = holder(solarFund.getId(), nirgendbank.getId(),
                "ApUVE9cHPeUJPFVnqmzQXP3K8j3tBHdFkLxY7mWoQ8S",
                null,
                bd("15000"), daysAgo(85));

        AssetHolder sfElbe = holder(solarFund.getId(), elbmuster.getId(),
                "BqWF0dIPfVKQGWyornARYQ4L9k4uCIeGlMzZ8nXpR9T",
                null,
                bd("10000"), daysAgo(85));

        AssetHolder sfRheinmuster = holder(solarFund.getId(), rheinmuster.getId(),
                "CrXG1eJQgWLRHXzpsoBSZR5M0l5vDJfHmNaA9oYqS0U",
                null,
                bd("10000"), daysAgo(88));

        // Abendmuster infra note holders (active settlement — recently acquired)
        AssetHolder inRheinmuster = holder(infraNote.getId(), rheinmuster.getId(),
                "0x7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D3E4F5A6B",
                "0xd0a1b2c3d4e5f6a7b8c9d0a1b2c3d4e5f6a7b8c9",
                bd("20000"), daysAgo(25));

        AssetHolder inWunschland = holder(infraNote.getId(), wunschland.getId(),
                "0x8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D3E4F5A6B7C",
                "0xe1b2c3d4e5f6a7b8c9d0e1b2c3d4e5f6a7b8c9d0",
                bd("15000"), daysAgo(25));

        AssetHolder inFantasia = holder(infraNote.getId(), fantasiaDigital.getId(),
                "0x9C0D1E2F3A4B5C6D7E8F9A0B1C2D3E4F5A6B7C8D",
                "0xf2c3d4e5f6a7b8c9d0f2c3d4e5f6a7b8c9d0e1b2",
                bd("10000"), daysAgo(28));

        // Musterhafen Confidential Equity holders
        holder(confEquity.getId(), nirgendbank.getId(),
                "0xA1B2c3D4e5f6a7b8c9d0a1B2c3d4e5f6A7B8C9d0",
                "0xa3b4c5d6e7f8a9b0c1d2a3b4c5d6e7f8a9b0c1d2",
                bd("1500"), daysAgo(40));

        holder(confEquity.getId(), elbmuster.getId(),
                "0xB2C3D4E5F6A7B8C9D0A1B2C3D4E5F6A7B8C9D0A1",
                "0xb4c5d6e7f8a9b0c1d2b4c5d6e7f8a9b0c1d2e3f4",
                bd("2000"), daysAgo(40));

        // ── Sperrvermerk (§16 eWpG holder block) ─────────────────────────────
        // A pledge notation on Rheinmuster Kapital's Green Bond position — demonstrates the
        // HolderBlock lifecycle (docs/compliance/sperrvermerk.md) with real data instead of an
        // empty table. Written directly in its terminal ACTIVE state, so the seeder submits no
        // on-chain freeze itself: the nightly Sperrvermerk reconcile (SperrvermerkFreezeService)
        // freezes the wallet on the Green Bond token like for any other block and records the
        // outcome in holder_block_freeze (a demo chain that is unreachable shows up there as a
        // FAILED freeze, which is the intended signal, not a seeding error);
        // createdBy/dualControlApproverId both point at the demo dual-control
        // admin since the seeder has only one extra distinct operator identity readily at hand
        // — this is a fixture, not a simulation of the live 4-eyes approval flow itself.
        holderBlock(rheinmuster.getId(), greenBond.getId(), gbRheinmuster.getWalletAddress(),
                HolderBlock.BlockType.PFANDRECHT,
                "Pfandvertrag zwischen Rheinmuster Kapital GmbH und Beispielsparkasse Musterstadt vom 2026-05-03, Az. PF-2026-0417",
                dualControlAdmin.getId());

        // ── Trade listings (active) ───────────────────────────────────────────

        // Nirgendbank selling Green Bond — OPEN
        TradeListing listGBNirgendbank = listing(
                greenBond.getId(), "DEMO-BOND-MC-001",
                "Musterhafen Green Bond 2024", "DE000A3H2XK1",
                TradingAssetType.BOND, TokenStandard.ERC20, Chain.ETHEREUM,
                nirgendbank.getId(), gbNirgendbank.getId(),
                bd("2000"), bd("2000"), bd("1050.00"),
                ListingStatus.OPEN,
                Set.of(PaymentOption.OFFCHAIN_SEPA, PaymentOption.STABLECOIN));
        priceInDemoStablecoin(listGBNirgendbank);

        // Elbmuster selling Equity Token — PARTIALLY_FILLED (3000 of 5000 sold)
        TradeListing listEQElbmuster = listing(
                equityToken.getId(), "DEMO-EQ-MC-001",
                "Musterhafen Digital Equity Series A", "DE000A3H2XL9",
                TradingAssetType.EQUITY, TokenStandard.ERC3643, Chain.POLYGON,
                elbmuster.getId(), eqElbe.getId(),
                bd("5000"), bd("2000"), bd("120.00"),
                ListingStatus.PARTIALLY_FILLED,
                Set.of(PaymentOption.OFFCHAIN_SEPA));

        // Rheinmuster selling Solar Fund — OPEN
        TradeListing listSFRheinmuster = listing(
                solarFund.getId(), "DEMO-FUND-AF-001",
                "Abendmuster Solar Infrastructure Fund", "DE000A3H9PL0",
                TradingAssetType.FUND, TokenStandard.SPL, Chain.SOLANA,
                rheinmuster.getId(), sfRheinmuster.getId(),
                bd("4000"), bd("4000"), bd("98.50"),
                ListingStatus.OPEN,
                Set.of(PaymentOption.OFFCHAIN_SEPA, PaymentOption.CBMT));

        // Wunschland selling Infra Note — OPEN (active settlement showcase)
        TradeListing listINWunschland = listing(
                infraNote.getId(), "DEMO-NOTE-AF-001",
                "Abendmuster Infrastructure Note 2025-I", "DE000A3H9PM8",
                TradingAssetType.NOTE, TokenStandard.ERC20, Chain.ETHEREUM,
                wunschland.getId(), inWunschland.getId(),
                bd("5000"), bd("5000"), bd("502.50"),
                ListingStatus.OPEN,
                Set.of(PaymentOption.OFFCHAIN_SEPA, PaymentOption.STABLECOIN, PaymentOption.CBMT));
        priceInDemoStablecoin(listINWunschland);

        // ── Trade executions (historical) ────────────────────────────────────

        // Fantasia bought 3000 equity from Elbmuster's partially-filled listing
        execution(listEQElbmuster.getId(),
                TradingAssetType.EQUITY, TokenStandard.ERC3643, Chain.POLYGON,
                equityToken.getId(), "DEMO-EQ-MC-001", "Musterhafen Digital Equity Series A", "DE000A3H2XL9",
                elbmuster.getId(), eqElbe.getId(),
                fantasiaDigital.getId(), eqFantasia.getId(),
                OrderType.MARKET, bd("3000"), bd("3000"), bd("118.00"),
                PaymentOption.OFFCHAIN_SEPA, SettlementStatus.SETTLED,
                "0xE3F4A5B6C7D8A1B2C3D4E5F6A7B8C9D0E1F2A3B4",
                daysAgo(15), daysAgo(15));

        // Nirgendbank bought 1000 Abendmuster Solar Fund (past filled listing — simulate history)
        TradeListing pastSFListing = listing(
                solarFund.getId(), "DEMO-FUND-AF-001",
                "Abendmuster Solar Infrastructure Fund", "DE000A3H9PL0",
                TradingAssetType.FUND, TokenStandard.SPL, Chain.SOLANA,
                elbmuster.getId(), sfElbe.getId(),
                bd("2000"), bd("0"), bd("96.00"),
                ListingStatus.FILLED,
                Set.of(PaymentOption.OFFCHAIN_SEPA));

        execution(pastSFListing.getId(),
                TradingAssetType.FUND, TokenStandard.SPL, Chain.SOLANA,
                solarFund.getId(), "DEMO-FUND-AF-001", "Abendmuster Solar Infrastructure Fund", "DE000A3H9PL0",
                elbmuster.getId(), sfElbe.getId(),
                nirgendbank.getId(), sfNirgendbank.getId(),
                OrderType.LIMIT, bd("2000"), bd("2000"), bd("96.00"),
                PaymentOption.OFFCHAIN_SEPA, SettlementStatus.SETTLED,
                "9xKz7YvRmT4jNpWoQ2bFcGhDsAuE8iLX5eMnPtVwHsJ",
                daysAgo(75), daysAgo(74));

        // Rheinmuster bought 1500 Green Bond from a previous (now-filled) listing by Nirgendbank
        TradeListing pastGBListing = listing(
                greenBond.getId(), "DEMO-BOND-MC-001",
                "Musterhafen Green Bond 2024", "DE000A3H2XK1",
                TradingAssetType.BOND, TokenStandard.ERC20, Chain.ETHEREUM,
                nirgendbank.getId(), gbNirgendbank.getId(),
                bd("1500"), bd("0"), bd("1020.00"),
                ListingStatus.FILLED,
                Set.of(PaymentOption.OFFCHAIN_SEPA, PaymentOption.STABLECOIN));

        execution(pastGBListing.getId(),
                TradingAssetType.BOND, TokenStandard.ERC20, Chain.ETHEREUM,
                greenBond.getId(), "DEMO-BOND-MC-001", "Musterhafen Green Bond 2024", "DE000A3H2XK1",
                nirgendbank.getId(), gbNirgendbank.getId(),
                rheinmuster.getId(), gbRheinmuster.getId(),
                OrderType.MARKET, bd("1500"), bd("1500"), bd("1020.00"),
                PaymentOption.OFFCHAIN_SEPA, SettlementStatus.SETTLED,
                "0xF4A5B6C7D8E9F0A1B2C3D4E5F6A7B8C9D0E1F2A3",
                daysAgo(160), daysAgo(160));

        // Wunschland bought Abendmuster Infra Note from Fantasia (pending settlement — recent)
        execution(listGBNirgendbank.getId(),
                TradingAssetType.NOTE, TokenStandard.ERC20, Chain.ETHEREUM,
                infraNote.getId(), "DEMO-NOTE-AF-001", "Abendmuster Infrastructure Note 2025-I", "DE000A3H9PM8",
                fantasiaDigital.getId(), inFantasia.getId(),
                wunschland.getId(), inWunschland.getId(),
                OrderType.MARKET, bd("3000"), bd("3000"), bd("501.00"),
                PaymentOption.STABLECOIN, SettlementStatus.PENDING,
                "0xA5B6C7D8E9F0A1B2C3D4E5F6A7B8C9D0E1F2A3B4",
                daysAgo(2), null);

        // ── Gas sponsorship (ERC-4337 paymaster budgets) ─────────────────────

        // Musterhafen's default: it sponsors gas for its own customers' transactions on every
        // future deployment unless a specific deployment overrides it below.
        gasSponsorshipPolicy(null, musterhafen.getId(), GasSponsorshipPolicy.Sponsor.ISSUER, bd("0.5"));

        // Abendmuster doesn't sponsor gas itself — the operator subsidizes Abendmuster's customers as
        // a growth incentive, demonstrating the other sponsor type at the issuer-default level.
        gasSponsorshipPolicy(null, abendmuster.getId(), GasSponsorshipPolicy.Sponsor.OPERATOR, bd("0.2"));

        // Deployment-level override: the operator sponsors gas specifically for the flagship
        // Green Bond deployment (a larger budget, to drive adoption of this issuance),
        // taking precedence over Musterhafen's own ISSUER-sponsored default above.
        gasSponsorshipPolicy(greenBondDeploy.getId(), null, GasSponsorshipPolicy.Sponsor.OPERATOR, bd("1.0"));

        // ── Indexed transfer history (green bond on Ethereum Sepolia) ────────
        // Mirrors the holder balances above (5000 / 3000 / 2000) so the asset history
        // tab and HolderDataService's transfer aggregation reconcile exactly.
        chainConfigs.findByIdentifier("ETHEREUM_SEPOLIA").ifPresent(sepolia -> {
            String gbContract = greenBondDeploy.getContractAddress();
            String nirgendbankW  = "0x1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B";
            String rheinW     = "0x2B3C4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C";
            String abendmusterW    = "0x3C4D5E6F7A8B9C0D1E2F3A4B5C6D7E8F9A0B1C2D";
            String zero       = "0x0000000000000000000000000000000000000000";
            tokenTransfer(greenBond.getId(), greenBondDeploy.getId(), sepolia.getId(), gbContract,
                    zero, nirgendbankW, bd("5500"), TokenTransfer.EventType.MINT,
                    "0x71a1b2c3d4e5f60718293a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c01",
                    7_412_100L, 0, daysAgo(175));
            tokenTransfer(greenBond.getId(), greenBondDeploy.getId(), sepolia.getId(), gbContract,
                    zero, rheinW, bd("3000"), TokenTransfer.EventType.MINT,
                    "0x71a1b2c3d4e5f60718293a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c02",
                    7_412_101L, 0, daysAgo(175));
            tokenTransfer(greenBond.getId(), greenBondDeploy.getId(), sepolia.getId(), gbContract,
                    zero, abendmusterW, bd("1500"), TokenTransfer.EventType.MINT,
                    "0x71a1b2c3d4e5f60718293a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c03",
                    7_448_990L, 0, daysAgo(170));
            tokenTransfer(greenBond.getId(), greenBondDeploy.getId(), sepolia.getId(), gbContract,
                    nirgendbankW, abendmusterW, bd("500"), TokenTransfer.EventType.TRANSFER,
                    "0x71a1b2c3d4e5f60718293a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c04",
                    7_991_204L, 2, daysAgo(100));
        });

        // ── DORA (Digital Operational Resilience Act) demo data ──────────────

        ThirdPartyProvider cloudProvider = thirdPartyProvider(
                "Beispielwolke Infrastructure AG", "CLOUD_HOSTING", ThirdPartyProvider.Criticality.CRITICAL,
                "DE", LocalDate.now().minusYears(2), LocalDate.now().plusMonths(8));
        thirdPartyProvider(
                "OpenSanctions Screening API", "SCREENING_PROVIDER", ThirdPartyProvider.Criticality.IMPORTANT,
                "NL", LocalDate.now().minusYears(1), LocalDate.now().plusMonths(5));

        ictIncident(IctIncident.Category.THIRD_PARTY_FAILURE, IctIncident.Severity.MEDIUM,
                "Elevated RPC latency on Ethereum testnet indexer",
                "GraphNodeSyncService reported degraded sync lag for ~40 minutes; no investor-facing impact.",
                IctIncident.Status.RESOLVED, daysAgo(21));
        ictIncident(IctIncident.Category.DATA_BREACH, IctIncident.Severity.MAJOR,
                "Suspicious login attempts against operator admin console",
                "Brute-force login attempts detected and blocked by LoginAttemptLimiter; no account compromised. "
                + "Reported to BaFin per Art. 19 within the 24h initial-notification window.",
                IctIncident.Status.REPORTED_TO_AUTHORITY, daysAgo(10));

        resilienceTest(ResilienceTest.TestType.VULNERABILITY_SCAN, "Operator portal + public API surface",
                false, null, LocalDate.now().minusMonths(2), LocalDate.now().plusMonths(10),
                ResilienceTest.Result.PASSED, "OWASP ZAP baseline scan — no high/critical findings.",
                "Internal Security Team");
        resilienceTest(ResilienceTest.TestType.TLPT, "T-REX identity registry + EwpgPaymaster (designated critical)",
                true, cloudProvider.getId(), LocalDate.now().minusMonths(8), LocalDate.now().plusMonths(28),
                ResilienceTest.Result.FINDINGS_OPEN,
                "Threat-led penetration test per RTS (EU) 2025/301 — two medium findings remediated, "
                + "one low-severity finding open (rate-limiting on claim issuance endpoint).",
                "Mustertest Cyber GmbH");

        log.info("Demo data seeded: 3 operator users (TOTP-enrolled), 7 companies, 14 company users, "
                + "14 KYC documents + 7 jurisdiction approvals, 15 assets, 1 holder block, "
                + "4 active listings, 4 trade executions, 4 indexed transfers, "
                + "3 gas sponsorship policies, 2 ICT incidents, 2 third-party providers, 2 resilience tests");
    }

    /** Evolves old demo volumes without requiring operators to discard their database. */
    private boolean hasCompleteDemoEntityBaseline() {
        return List.of("DEMO-AF-001", "DEMO-NI-001", "DEMO-RK-001", "DEMO-FD-001").stream()
                .allMatch(number -> entities.findByEntityNumber(number).isPresent());
    }

    private void reconcileEvmProductCatalog() {
        LegalEntity musterhafen = requireDemoEntity("DEMO-MC-001");
        LegalEntity abendmuster = requireDemoEntity("DEMO-AF-001");
        LegalEntity nirgendbank = requireDemoEntity("DEMO-NI-001");
        LegalEntity rheinmuster = requireDemoEntity("DEMO-RK-001");
        LegalEntity fantasia = requireDemoEntity("DEMO-FD-001");

        // Older fixtures placed this row on Polygon. Keep the historical deployment and add
        // the Ethereum row which the Anvil linker replaces with the live ERC-3643 proxy.
        Asset equity = assets.findByAssetNumber("DEMO-EQ-MC-001")
                .orElseThrow(() -> new IllegalStateException("Demo equity asset is missing"));
        ensureEthereumDeployment(equity, "0x9C3dF55A7cE1b86B5dFe3b3E1c2A4B6D8F0E2A4C", "66");

        Asset uniqueNote = ensureDemoAsset("DEMO-NFT-MC-001", "Musterhafen Unique Asset Notes",
                "DE000A3H2XR8", musterhafen.getId(), TokenStandard.ERC721, Jurisdiction.DE_EWPG,
                OnchainLevel.SIMPLE, Map.of("assetType", "NOTE", "currency", "EUR", "totalSupply", 5,
                        "description", "Five individually identifiable asset-backed notes demonstrating ERC-721"));
        ensureEthereumDeployment(uniqueNote, "0x1111111111111111111111111111111111111111", "11");
        ensureDemoHolder(uniqueNote, nirgendbank, "0x70997970c51812dc3a010c7d01b50e0d17dc79c8", "61", "1");

        Asset maturityNote = ensureDemoAsset("DEMO-SFT-MC-001", "Musterhafen Maturity Notes 2030/31",
                "DE000A3H2XS6", musterhafen.getId(), TokenStandard.ERC3525, Jurisdiction.DE_EWPG,
                OnchainLevel.CONTROL, Map.of("assetType", "BOND", "currency", "EUR", "totalSupply", 750000,
                        "description", "Semi-fungible positions grouped into maturity slots using ERC-3525"));
        ensureEthereumDeployment(maturityNote, "0x2222222222222222222222222222222222222222", "22");
        ensureDemoHolder(maturityNote, nirgendbank, "0x70997970c51812dc3a010c7d01b50e0d17dc79c8", "63", "50000");

        Asset liquidityFund = ensureDemoAsset("DEMO-VAULT-AF-001", "Abendmuster Registerwerk Liquidity Fund",
                "DE000A3H9PP1", abendmuster.getId(), TokenStandard.ERC4626, Jurisdiction.LU_CSSF,
                OnchainLevel.SIMPLE, Map.of("assetType", "FUND", "currency", "EUR", "navPerToken", 1.0,
                        "description", "Synchronous tokenized liquidity fund demonstrating ERC-4626 deposits and redemptions"));
        ensureEthereumDeployment(liquidityFund, "0x3333333333333333333333333333333333333333", "33");
        ensureDemoHolder(liquidityFund, abendmuster, "0x90f79bf6eb2c4f870365e785982e1f101e93b906", "64", "100000");

        Asset privateCredit = ensureDemoAsset("DEMO-VAULT-AF-002", "Abendmuster Private Credit Fund",
                "DE000A3H9PQ9", abendmuster.getId(), TokenStandard.ERC7540, Jurisdiction.LU_CSSF,
                OnchainLevel.CONTROL, Map.of("assetType", "FUND", "currency", "EUR", "navPerToken", 1.025,
                        "description", "Asynchronous fund with operator-reviewed request settlement using ERC-7540"));
        ensureEthereumDeployment(privateCredit, "0x4444444444444444444444444444444444444444", "44");
        ensureDemoHolder(privateCredit, fantasia, "0x15d34aaf54267db7d7c367839aaf71a00a2c6a65", "65", "75000");

        Asset commodity = ensureDemoAsset("DEMO-COMM-AF-001", "Abendmuster Commodity Access Token",
                null, abendmuster.getId(), TokenStandard.ERC1155, Jurisdiction.LI_TVTG,
                OnchainLevel.SIMPLE, Map.of("assetType", "COMMODITY", "currency", "EUR", "totalSupply", 1500,
                        "description", "Multi-class commodity exposure token demonstrating ERC-1155 tranches"));
        ensureEthereumDeployment(commodity, "0x5555555555555555555555555555555555555555", "55");
        ensureDemoHolder(commodity, rheinmuster, "0x3c44cdddb6a900fa2b585dd299e03d12fa4293bc", "62", "200");
    }

    private LegalEntity requireDemoEntity(String entityNumber) {
        return entities.findByEntityNumber(entityNumber)
                .orElseThrow(() -> new IllegalStateException("Demo entity is missing: " + entityNumber));
    }

    private Asset ensureDemoAsset(String number, String name, String isin, java.util.UUID issuerId,
                                  TokenStandard standard, Jurisdiction jurisdiction, OnchainLevel level,
                                  Map<String, Object> publicData) {
        Asset existing = assets.findByAssetNumber(number).orElse(null);
        if (existing != null) {
            if (existing.getStatus() != AssetStatus.ISSUED) {
                existing.setStatus(AssetStatus.ISSUED);
                existing.setLastHolderSyncTime(daysAgo(1));
                assets.save(existing);
            }
            return existing;
        }
        return asset(number, name, isin, issuerId, standard, AssetStatus.ISSUED,
                jurisdiction, level, publicData);
    }

    private void ensureEthereumDeployment(Asset asset, String address, String hashByte) {
        boolean present = deployments.findByAssetId(asset.getId()).stream()
                .anyMatch(d -> d.getChain() == Chain.ETHEREUM && d.getNetwork() == Network.TESTNET);
        if (!present) {
            deployment(asset.getId(), Chain.ETHEREUM, Network.TESTNET, address,
                    "0x" + hashByte.repeat(32), daysAgo(1));
        }
    }

    private void ensureDemoHolder(Asset asset, LegalEntity investor, String wallet,
                                  String hashByte, String nominalAmount) {
        if (!holders.existsActiveByAssetIdAndInvestorId(asset.getId(), investor.getId())) {
            holder(asset.getId(), investor.getId(), wallet, "0x" + hashByte.repeat(32),
                    bd(nominalAmount), daysAgo(1));
        }
    }

    private void tokenTransfer(java.util.UUID assetId, java.util.UUID deploymentId,
            java.util.UUID chainConfigId, String contractAddress, String from, String to,
            BigDecimal amount, TokenTransfer.EventType eventType, String txHash,
            long blockNumber, int logIndex, Instant occurredAt) {
        TokenTransfer t = new TokenTransfer();
        t.setAssetId(assetId);
        t.setDeploymentId(deploymentId);
        t.setChainConfigId(chainConfigId);
        t.setContractAddress(contractAddress);
        t.setFromAddress(from);
        t.setToAddress(to);
        t.setAmount(amount);
        t.setEventType(eventType);
        t.setTxHash(txHash);
        t.setBlockNumber(blockNumber);
        t.setLogIndex(logIndex);
        t.setOccurredAt(occurredAt);
        t.setExplorerTxUrl("https://sepolia.etherscan.io/tx/" + txHash);
        tokenTransfers.save(t);
    }

    private ThirdPartyProvider thirdPartyProvider(String name, String category,
            ThirdPartyProvider.Criticality criticality, String country,
            LocalDate contractStart, LocalDate contractEnd) {
        ThirdPartyProvider p = new ThirdPartyProvider();
        p.setName(name);
        p.setCategory(category);
        p.setCriticality(criticality);
        p.setCountry(country);
        p.setContractStart(contractStart);
        p.setContractEnd(contractEnd);
        return thirdPartyProviders.save(p);
    }

    private void ictIncident(IctIncident.Category category, IctIncident.Severity severity,
            String title, String description, IctIncident.Status status, Instant detectedAt) {
        IctIncident incident = new IctIncident();
        incident.setCategory(category);
        incident.setSeverity(severity);
        incident.setTitle(title);
        incident.setDescription(description);
        incident.setDetectedAt(detectedAt);
        incident.setAwarenessAt(detectedAt);
        incident.setStatus(status);
        if (severity == IctIncident.Severity.MAJOR) {
            incident.setClassifiedAt(detectedAt);
            incident.setClassificationDeadline(detectedAt.plus(4, ChronoUnit.HOURS));
            incident.setClassificationReason("Demo data");
            incident.setInitialReportDeadline(detectedAt.plus(24, ChronoUnit.HOURS));
            incident.setFinalReportDeadline(detectedAt.plus(30, ChronoUnit.DAYS));
            if (status == IctIncident.Status.REPORTED_TO_AUTHORITY) {
                incident.setInitialReportedAt(detectedAt.plus(6, ChronoUnit.HOURS));
                incident.setAuthorityRef("BAFIN-2026-DORA-0042");
                incident.setIntermediateReportDeadline(incident.getInitialReportedAt().plus(72, ChronoUnit.HOURS));
                incident.setIntermediateReportedAt(incident.getInitialReportedAt().plus(60, ChronoUnit.HOURS));
            }
        }
        if (status == IctIncident.Status.RESOLVED) {
            incident.setResolvedAt(detectedAt.plus(40, ChronoUnit.MINUTES));
        }
        ictIncidents.save(incident);
    }

    private void resilienceTest(ResilienceTest.TestType testType, String scope, boolean tlptRequired,
            java.util.UUID thirdPartyProviderId, LocalDate performedAt, LocalDate nextDueDate,
            ResilienceTest.Result result, String findings, String testerName) {
        ResilienceTest test = new ResilienceTest();
        test.setTestType(testType);
        test.setScope(scope);
        test.setTlptRequired(tlptRequired);
        test.setThirdPartyProviderId(thirdPartyProviderId);
        test.setPerformedAt(performedAt);
        test.setNextDueDate(nextDueDate);
        test.setResult(result);
        test.setFindings(findings);
        test.setTesterName(testerName);
        resilienceTests.save(test);
    }

    private void gasSponsorshipPolicy(java.util.UUID assetDeploymentId, java.util.UUID issuerId,
                                      GasSponsorshipPolicy.Sponsor sponsor, BigDecimal monthlyCapEth) {
        GasSponsorshipPolicy policy = new GasSponsorshipPolicy();
        policy.setAssetDeploymentId(assetDeploymentId);
        policy.setIssuerId(issuerId);
        policy.setSponsor(sponsor);
        policy.setMonthlyCapEth(monthlyCapEth);
        policy.setActive(true);
        gasSponsorshipPolicies.save(policy);
    }

    // ── Node seeding ──────────────────────────────────────────────────────────

    private void syncPublicNodes() {
        // Public keyless RPC nodes; verified working 2026-05-07.
        // Demo mode uses this list as the source of truth for both chain_config RPC URLs
        // and the operator-visible rpc_node rows.
        Map<String, List<NodeDef>> defsByChain = demoNodeDefs().stream()
                .collect(Collectors.groupingBy(
                        NodeDef::chainIdentifier,
                        LinkedHashMap::new,
                        Collectors.toCollection(ArrayList::new)));

        for (var entry : defsByChain.entrySet()) {
            chainConfigs.findByIdentifier(entry.getKey())
                    .ifPresent(chain -> syncChainNodes(chain, entry.getValue()));
        }
    }

    private List<NodeDef> demoNodeDefs() {
        return List.of(
                // Ethereum Mainnet
                new NodeDef("ETHEREUM_MAINNET", "https://eth.llamarpc.com", "LlamaRPC", true),
                new NodeDef("ETHEREUM_MAINNET", "https://ethereum.publicnode.com", "PublicNode", true),
                new NodeDef("ETHEREUM_MAINNET", "https://eth.drpc.org", "dRPC", true),
                // The Compose demo uses an isolated Anvil ledger with Sepolia's numeric chain ID.
                // Chain ID equality is not chain identity: mixing real Sepolia nodes into this
                // pool would let routing/finality compare different genesis histories. Keep the
                // demo chain entirely Anvil-backed; LocalLendingDemoSeeder later marks this node
                // and its Chaincache facade exclusive before any on-chain demo work begins.
                new NodeDef("ETHEREUM_SEPOLIA", "http://anvil:8545", "Local Anvil", true),
                // Polygon Mainnet
                new NodeDef("POLYGON_MAINNET", "https://polygon.publicnode.com", "PublicNode", true),
                new NodeDef("POLYGON_MAINNET", "https://polygon.drpc.org", "dRPC", true),
                // Polygon Amoy
                new NodeDef("POLYGON_AMOY", "https://rpc-amoy.polygon.technology", "Polygon Foundation", true),
                new NodeDef("POLYGON_AMOY", "https://polygon-amoy.publicnode.com", "PublicNode", true),
                // Base Mainnet
                new NodeDef("BASE_MAINNET", "https://mainnet.base.org", "Base", true),
                new NodeDef("BASE_MAINNET", "https://base.llamarpc.com", "LlamaRPC", true),
                // Base Sepolia
                new NodeDef("BASE_SEPOLIA", "https://sepolia.base.org", "Base", true),
                new NodeDef("BASE_SEPOLIA", "https://base-sepolia-rpc.publicnode.com", "PublicNode", true),
                new NodeDef("BASE_SEPOLIA", "https://base-sepolia.drpc.org", "dRPC", true),
                // Solana
                new NodeDef("SOLANA_MAINNET", "https://api.mainnet-beta.solana.com", "Solana Labs", true),
                new NodeDef("SOLANA_DEVNET", "https://api.devnet.solana.com", "Solana Labs", true),
                // Arbitrum One
                new NodeDef("ARBITRUM_MAINNET", "https://arbitrum.publicnode.com", "PublicNode", true),
                new NodeDef("ARBITRUM_MAINNET", "https://arbitrum.drpc.org", "dRPC", true),
                // Arbitrum Sepolia
                new NodeDef("ARBITRUM_SEPOLIA", "https://sepolia-rollup.arbitrum.io/rpc", "Offchain Labs", true),
                new NodeDef("ARBITRUM_SEPOLIA", "https://arbitrum-sepolia.publicnode.com", "PublicNode", true),
                // Avalanche C-Chain
                new NodeDef("AVALANCHE_MAINNET", "https://api.avax.network/ext/bc/C/rpc", "Ava Labs", true),
                new NodeDef("AVALANCHE_MAINNET", "https://avalanche.publicnode.com/ext/bc/C/rpc", "PublicNode", true),
                new NodeDef("AVALANCHE_MAINNET", "https://avalanche.drpc.org", "dRPC", true),
                // Avalanche Fuji
                new NodeDef("AVALANCHE_FUJI", "https://api.avax-test.network/ext/bc/C/rpc", "Ava Labs", true),
                new NodeDef("AVALANCHE_FUJI", "https://avalanche-fuji-c-chain-rpc.publicnode.com", "PublicNode", true),
                // Optimism
                new NodeDef("OPTIMISM_MAINNET", "https://mainnet.optimism.io", "OP Labs", true),
                new NodeDef("OPTIMISM_MAINNET", "https://optimism.publicnode.com", "PublicNode", true),
                new NodeDef("OPTIMISM_MAINNET", "https://optimism.drpc.org", "dRPC", true),
                // Optimism Sepolia
                new NodeDef("OPTIMISM_SEPOLIA", "https://sepolia.optimism.io", "OP Labs", true),
                new NodeDef("OPTIMISM_SEPOLIA", "https://optimism-sepolia.publicnode.com", "PublicNode", true),
                // Starknet (stub chains — disabled nodes visible in operator UI)
                new NodeDef("STARKNET_MAINNET", "https://rpc.starknet.lava.build", "Lava", false),
                new NodeDef("STARKNET_MAINNET", "https://api.cartridge.gg/x/starknet/mainnet", "Cartridge", false),
                new NodeDef("STARKNET_SEPOLIA", "https://api.cartridge.gg/x/starknet/sepolia", "Cartridge", false),
                // Stellar RPC (informational only). The SDF runs no public mainnet RPC.
                new NodeDef("STELLAR_TESTNET", "https://soroban-testnet.stellar.org", "SDF Stellar RPC Testnet", false),
                // Canton: operators wire their own participant via CANTON_DEVNET_LEDGER_URL.
                // The devnet rpc_url is populated from that env var at runtime (see below).
                new NodeDef("CANTON_DEVNET", cantonDevnetUrl(), "Local Participant", !cantonDevnetUrl().isBlank())
        );
    }

    private String cantonDevnetUrl() {
        return cantonDevnetLedgerUrl != null ? cantonDevnetLedgerUrl.strip() : "";
    }

    private void syncChainNodes(ChainConfig chain, List<NodeDef> defs) {
        syncChainRpcUrls(chain, defs);

        Map<String, RpcNode> existingByUrl = rpcNodes.findByChainConfig_Identifier(chain.getIdentifier()).stream()
                .collect(Collectors.toMap(
                        RpcNode::getUrl,
                        node -> node,
                        (left, right) -> left,
                        LinkedHashMap::new));

        for (NodeDef def : defs) {
            RpcNode existing = existingByUrl.get(def.url());
            if (existing == null) {
                rpcNode(chain, def.url(), def.label(), def.enabled());
                continue;
            }

            boolean changed = false;
            if (!Objects.equals(existing.getLabel(), def.label())) {
                existing.setLabel(def.label());
                changed = true;
            }
            if (existing.isEnabled() != def.enabled()) {
                existing.setEnabled(def.enabled());
                changed = true;
            }

            if (changed) {
                rpcNodes.save(existing);
            }
        }
    }

    private void syncChainRpcUrls(ChainConfig chain, List<NodeDef> defs) {
        List<String> urls = defs.stream()
                .map(NodeDef::url)
                .filter(url -> !url.isBlank())
                .toList();
        if (urls.isEmpty()) {
            return;
        }

        String primaryUrl = urls.getFirst();
        List<String> fallbackUrls = urls.size() > 1 ? urls.subList(1, urls.size()) : List.of();

        boolean changed = false;
        if (!Objects.equals(chain.getRpcUrl(), primaryUrl)) {
            chain.setRpcUrl(primaryUrl);
            changed = true;
        }
        if (!Objects.equals(chain.getFallbackRpcUrlList(), fallbackUrls)) {
            chain.setFallbackRpcUrlList(fallbackUrls);
            changed = true;
        }

        if (changed) {
            chainConfigs.save(chain);
        }
    }

    /**
     * Seeds the demo stack's chaincache connection: an additional {@code CHAINCACHE}-kind
     * {@link RpcNode} on the configured chain (this stack's anvil devnet, reached via
     * chaincache's own configured chain key — see docker-compose.yml's chaincache workload(s)),
     * alongside the same-ledger direct-RPC nodes {@link #syncPublicNodes} already seeds for that
     * chain. The local demo deliberately never mixes public Sepolia with its Anvil devnet even
     * though both report chain id 11155111; finality domains require a common genesis history.
     * When
     * the showcase is enabled, this gives the operator node list a real capability comparison;
     * when disabled, an existing showcase row is retained but disabled for clean re-enablement.
     *
     * <p>Idempotency key is {@code (chainConfigId, url)} — never {@code kind}, which is mutable
     * (owned by {@code RpcNodeService#redetectAll}'s auto-detection and can legitimately flip
     * between DIRECT_RPC and CHAINCACHE on its own, e.g. after a transient probe failure). Keying
     * on {@code kind} previously meant exactly that kind of blip made this method fail to find
     * "the" chaincache node on the next boot and seed a second, duplicate row for the same URL —
     * The unique index on {@code (chain_config_id, lower(url))} now also guards against that at
     * the schema level.
     *
     * <p>For that same reason, an <em>existing</em> row found by URL never has its
     * kind/managementUrl/remoteChainKey touched here, whatever they currently are — those columns
     * are {@code RpcNodeService}'s to own and reconcile via its own redetection job, not this
     * seeder's to reassert over. Only a brand-new row gets them pre-set (optimistically, so a
     * fresh demo stack shows the chaincache showcase node correctly from the moment the backend
     * comes up, not ~15s later once the first redetect tick runs); reconciling label/enabled on
     * every run (matching {@link #syncChainNodes}'s own check-and-update idiom) is safe regardless
     * of kind.
     */
    private void syncChaincacheDemoNode(String chainIdentifier, String url, String label,
            String managementUrl, String remoteChainKey, boolean enabled) {
        chainConfigs.findByIdentifier(chainIdentifier).ifPresent(chain -> {
            Optional<RpcNode> existing = rpcNodes.findByChainConfig_Identifier(chainIdentifier).stream()
                    .filter(n -> url.equalsIgnoreCase(n.getUrl()))
                    .findFirst();

            if (existing.isEmpty() && !enabled) {
                return;
            }
            RpcNode node = existing.orElseGet(
                    () -> newChaincacheNode(chain, url, managementUrl, remoteChainKey));

            boolean changed = node.getId() == null;
            changed |= setIfChanged(node::getLabel, node::setLabel, label);
            if (node.isEnabled() != enabled) {
                node.setEnabled(enabled);
                changed = true;
            }
            if (changed) {
                rpcNodes.save(node);
            }
            // finalitySource is intentionally left untouched here: it is fully auto-derived by
            // RpcNodeService#recomputeFinalitySource, never seeder-set — the periodic
            // RpcNodeService#redetectAll job (15s after boot) picks up this node's CHAINCACHE
            // kind on its first tick and flips the chain over itself, same as a live admin add.
        });
    }

    private RpcNode newChaincacheNode(ChainConfig chain, String url, String managementUrl,
                                      String remoteChainKey) {
        RpcNode fresh = new RpcNode();
        fresh.setChainConfig(chain);
        fresh.setUrl(url);
        fresh.setKind(RpcNode.NodeKind.CHAINCACHE);
        fresh.setManagementUrl(managementUrl);
        fresh.setRemoteChainKey(remoteChainKey);
        return fresh;
    }

    private static boolean setIfChanged(java.util.function.Supplier<String> getter,
                                        java.util.function.Consumer<String> setter, String desired) {
        if (Objects.equals(getter.get(), desired)) {
            return false;
        }
        setter.accept(desired);
        return true;
    }

    private void rpcNode(ChainConfig chain, String url, String label, boolean enabled) {
        RpcNode n = new RpcNode();
        n.setChainConfig(chain);
        n.setUrl(url);
        n.setLabel(label);
        n.setEnabled(enabled);
        rpcNodes.save(n);
    }

    // ── Builder helpers ───────────────────────────────────────────────────────

    private LegalEntity entity(String number, String name, EntityType type,
                               String lei, String regNumber, LocalDate incorporated) {
        LegalEntity e = new LegalEntity();
        e.setEntityNumber(number);
        e.setCurrentName(name);
        e.setType(type);
        e.setStatus(EntityStatus.ACTIVE);
        e.setKycStatus(KycStatus.APPROVED);
        e.setKycExpiryDate(LocalDate.now().plusYears(2));
        e.setLeiCode(lei);
        e.setRegistrationNumber(regNumber);
        e.setRegistrationCountry("DE");
        e.setIncorporationDate(incorporated);
        return entities.save(e);
    }

    private AppUser user(String email, String fullName, AppUserRole role, java.util.UUID entityId) {
        return userWithRoles(email, fullName, Set.of(role), entityId);
    }

    private AppUser userWithRoles(String email, String fullName, Set<AppUserRole> roles, java.util.UUID entityId) {
        return users.findByEmailIgnoreCase(email).orElseGet(() -> {
            AppUser u = new AppUser();
            u.setEmail(email);
            u.setFullName(fullName);
            u.setPasswordHash(encoder.encode("demo1234!"));
            u.setRoles(roles);
            u.setLegalEntityId(entityId);
            u.setAuthProvider(UserAuthProvider.LOCAL);
            u.setEnabled(true);
            return users.save(u);
        });
    }

    /**
     * An issuer's company admin, TOTP-enrolled with {@link #DEMO_TOTP_SECRET}: the issuer's own primary-market
     * actions (confirm payment, settle, release) need the user's own step-up, which under built-in sign-in is a
     * TOTP code. Settling also needs a second approver, who is an operator.
     */
    private AppUser issuerAdminWithTotp(String email, String fullName, Set<AppUserRole> roles, java.util.UUID entityId) {
        AppUser u = userWithRoles(email, fullName, roles, entityId);
        if (!u.isTotpEnabled()) {
            u.setTotpEnabled(true);
            u.setTotpEnrolledAt(Instant.now());
            u.setTotpSecret(totpSecrets.encrypt(u.getId(), DEMO_TOTP_SECRET));
            u.setTotpSecretKid(totpSecrets.kid());
            u = users.save(u);
        }
        return u;
    }

    /** Seeds an operator (REGISTRY_ADMIN / COMPLIANCE_OFFICER / AUDIT) user, TOTP-enrolled with
     *  {@link #DEMO_TOTP_SECRET} so step-up + dual-control flows are exercisable in demo mode. */
    private AppUser operatorUser(String email, String fullName, AppUserRole role) {
        return users.findByEmailIgnoreCase(email).orElseGet(() -> {
            AppUser u = new AppUser();
            u.setEmail(email);
            u.setFullName(fullName);
            u.setPasswordHash(encoder.encode("demo1234!"));
            u.setRole(role);
            u.setAuthProvider(UserAuthProvider.LOCAL);
            u.setEnabled(true);
            u.setTotpEnabled(true);
            u.setTotpEnrolledAt(Instant.now());
            AppUser saved = users.save(u);
            // Stored as enrolment stores it: encrypted, bound to the new row's id.
            saved.setTotpSecret(totpSecrets.encrypt(saved.getId(), DEMO_TOTP_SECRET));
            saved.setTotpSecretKid(totpSecrets.kid());
            return users.save(saved);
        });
    }

    /** Representative (not exhaustive) KYC baseline: two documents matching the DE_EWPG
     *  checklist (JurisdictionRequirementConfig) plus one APPROVED jurisdiction approval —
     *  without this, every demo entity was "KYC APPROVED" with zero supporting evidence. */
    private void seedKycBasics(LegalEntity e, java.util.UUID approvedBy) {
        kycDocument(e.getId(), KycDocument.DocumentType.COMMERCIAL_REGISTER_EXTRACT,
                "handelsregisterauszug-" + e.getEntityNumber() + ".pdf", Jurisdiction.DE_EWPG);
        kycDocument(e.getId(), KycDocument.DocumentType.UBO_DECLARATION,
                "wirtschaftlich-berechtigte-" + e.getEntityNumber() + ".pdf", Jurisdiction.DE_EWPG);

        KycJurisdictionApproval approval = new KycJurisdictionApproval();
        approval.setEntityId(e.getId());
        approval.setJurisdiction(Jurisdiction.DE_EWPG);
        approval.setStatus(KycJurisdictionApproval.Status.APPROVED);
        approval.setApprovedBy(approvedBy);
        approval.setApprovedAt(daysAgo(200));
        approval.setExpiresAt(LocalDate.now().plusYears(2));
        kycJurisdictionApprovals.save(approval);
    }

    private void kycDocument(java.util.UUID entityId, KycDocument.DocumentType type, String fileName,
                              Jurisdiction jurisdiction) {
        byte[] content = ("Demo placeholder content for " + type + " (" + fileName + ") — "
                + "not a real regulatory document.").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        KycDocument doc = new KycDocument();
        doc.setLegalEntityId(entityId);
        doc.setDocumentType(type);
        doc.setMimeType("application/pdf");
        doc.setFileName(fileName);
        doc.setStorageRef("inline");
        doc.setContentHash(sha256Hex(content));
        doc.setSizeBytes((long) content.length);
        doc.setExpiresAt(LocalDate.now().plusYears(1));
        doc.setJurisdiction(jurisdiction);
        doc = kycDocuments.save(doc);

        KycDocumentContent stored = new KycDocumentContent();
        stored.setId(doc.getId());
        stored.setContent(content);
        kycDocumentContents.save(stored);
    }

    private void holderBlock(java.util.UUID entityId, java.util.UUID assetId, String walletAddress,
                              HolderBlock.BlockType type, String legalBasis, java.util.UUID createdBy) {
        HolderBlock block = new HolderBlock();
        block.setEntityId(entityId);
        block.setAssetId(assetId);
        block.setWalletAddress(walletAddress);
        block.setBlockType(type);
        block.setStatus(HolderBlock.Status.ACTIVE);
        block.setLegalBasis(legalBasis);
        block.setStartsAt(daysAgo(14));
        block.setCreatedBy(createdBy);
        block.setDualControlApproverId(createdBy);
        block.setDualControlApprovedAt(daysAgo(14));
        holderBlocks.save(block);
    }

    private static String sha256Hex(byte[] content) {
        return de.makibytes.registerwerk.crypto.api.Hashes.sha256Hex(content);
    }

    private Asset asset(String number, String name, String isin,
                        java.util.UUID issuerId, TokenStandard standard,
                        AssetStatus status, Jurisdiction jurisdiction,
                        OnchainLevel level, Map<String, Object> publicData) {
        Asset a = new Asset();
        a.setAssetNumber(number);
        a.setName(name);
        a.setIsin(isin);
        a.setIssuerId(issuerId);
        a.setTokenStandard(standard);
        a.setStatus(status);
        a.setJurisdiction(jurisdiction);
        a.setOnchainLevel(level);
        a.setPublicData(publicData);
        if (status == AssetStatus.ISSUED) {
            a.setLastHolderSyncTime(daysAgo(1));
        }
        return assets.save(a);
    }

    private AssetDeployment deployment(java.util.UUID assetId, Chain chain, Network network,
                                       String address, String tx, Instant deployedAt) {
        AssetDeployment d = new AssetDeployment();
        d.setAssetId(assetId);
        d.setChain(chain);
        d.setNetwork(network);
        d.setContractAddress(address);
        d.setDeployedByTx(tx.length() > 66 ? tx.substring(0, 66) : tx);
        d.setDeployedAt(deployedAt);
        d.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        // C5: record the decimals a deployment of this standard gets from the deployers (0 for the register tokens).
        d.setTokenDecimals(de.makibytes.registerwerk.deployment.api.RegisterUnits.deployedDecimals(
                assets.findById(assetId).map(Asset::getTokenStandard).orElse(null)));
        return deployments.save(d);
    }

    /**
     * Seeds {@link AssetBondTerms} for the Canton institutional bond — before this,
     * {@code AssetBondTerms} had zero rows anywhere in the demo instance, so an issuer-proposed
     * CALL (see {@code CorporateActionProposalValidator}) had no bond to attach to and was
     * untestable end-to-end in the demo stack. {@code callable = true} with a two-entry
     * {@code callSchedule} lets the demo issuer ({@code heinz.weber@musterhafen-capital.example}) propose
     * a CALL by {@code callScheduleIndex} against a real schedule, not just a custom date.
     */
    private void seedCantonBondTerms(java.util.UUID assetId) {
        AssetBondTerms terms = new AssetBondTerms();
        terms.setAssetId(assetId);
        terms.setFaceValue(bd("5000"));
        terms.setCurrencyIso("EUR");
        terms.setIssueDate(LocalDate.of(2023, 6, 30));
        terms.setMaturityDate(LocalDate.of(2033, 6, 30));
        terms.setCouponRate(bd("0.042"));
        terms.setIssuePrice(BigDecimal.ONE);
        terms.setDayCount(DayCountConvention.ACT_ACT_ICMA);
        terms.setPaymentFrequency(PaymentFrequency.ANNUAL);
        terms.setCallable(true);
        terms.setCallSchedule(List.of(
                Map.of("callDate", "2028-06-30", "callPrice", bd("101.00")),
                Map.of("callDate", "2030-06-30", "callPrice", bd("100.50"))));
        terms.setBondStatus(BondStatus.ACTIVE);
        bondTerms.save(terms);
    }

    private AssetHolder holder(java.util.UUID assetId, java.util.UUID investorId,
                               String wallet, String whitelistTx,
                               BigDecimal amount, Instant acquired) {
        AssetHolder h = new AssetHolder();
        h.setAssetId(assetId);
        h.setInvestorId(investorId);
        h.setWalletAddress(wallet);
        h.setNominalAmount(amount);
        h.setWhitelisted(true);
        h.setWhitelistTxHash(whitelistTx);
        h.setAcquisitionDate(acquired.atZone(java.time.ZoneOffset.UTC).toLocalDate());
        return holders.save(h);
    }

    private TradeListing listing(java.util.UUID assetId, String assetNumber, String assetName,
                                 String isin, TradingAssetType assetType, TokenStandard standard,
                                 Chain chain, java.util.UUID sellerEntityId, java.util.UUID sellerHolderId,
                                 BigDecimal total, BigDecimal available, BigDecimal price,
                                 ListingStatus status, Set<PaymentOption> paymentOptions) {
        TradeListing l = new TradeListing();
        l.setAssetId(assetId);
        l.setAssetNumber(assetNumber);
        l.setAssetName(assetName);
        l.setIsin(isin);
        l.setAssetType(assetType);
        l.setTokenStandard(standard);
        l.setChain(chain);
        l.setSellerEntityId(sellerEntityId);
        l.setSellerHolderId(sellerHolderId);
        l.setQuantityTotal(total);
        l.setQuantityAvailable(available);
        l.setPricePerUnit(price);
        l.setStatus(status);
        l.setVenueCode(TradingVenueCode.SIMULATED);
        l.setAllowedPaymentOptions(paymentOptions);
        l.setAllowInstantSettlement(demoInstantSettlement
                && (status == ListingStatus.OPEN || status == ListingStatus.PARTIALLY_FILLED));
        return listings.save(l);
    }

    /** Paid in the demo stablecoin, a purchase of a deployed asset settles on the demo chain. */
    private void priceInDemoStablecoin(TradeListing listing) {
        listing.setCurrency("EUR");
        listing.setPaymentRailCode("aueur");
        listings.save(listing);
    }

    private void execution(java.util.UUID listingId,
                           TradingAssetType assetType, TokenStandard standard, Chain chain,
                           java.util.UUID assetId, String assetNumber, String assetName, String isin,
                           java.util.UUID sellerEntityId, java.util.UUID sellerHolderId,
                           java.util.UUID buyerEntityId, java.util.UUID buyerHolderId,
                           OrderType orderType, BigDecimal requested, BigDecimal executed,
                           BigDecimal unitPrice, PaymentOption payment, SettlementStatus settlement,
                           String walletAddress, Instant createdAt, Instant settledAt) {
        TradeExecution ex = new TradeExecution();
        ex.setListingId(listingId);
        ex.setVenueCode(TradingVenueCode.SIMULATED);
        ex.setAssetType(assetType);
        ex.setTokenStandard(standard);
        ex.setChain(chain);
        ex.setAssetId(assetId);
        ex.setAssetNumber(assetNumber);
        ex.setAssetName(assetName);
        ex.setIsin(isin);
        ex.setSellerEntityId(sellerEntityId);
        ex.setSellerHolderId(sellerHolderId);
        ex.setBuyerEntityId(buyerEntityId);
        ex.setBuyerHolderId(buyerHolderId);
        ex.setOrderType(orderType);
        ex.setRequestedQuantity(requested);
        ex.setExecutedQuantity(executed);
        ex.setUnitPrice(unitPrice);
        ex.setTotalPrice(executed.multiply(unitPrice));
        ex.setPaymentOption(payment);
        ex.setSettlementStatus(settlement);
        ex.setWalletPreferenceMode(WalletPreferenceMode.CUSTOM_ADDRESS);
        ex.setWalletAddress(walletAddress);
        ex.setSettledAt(settledAt);
        executions.save(ex);
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static Instant daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }
}
