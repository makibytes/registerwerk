package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import com.daml.ledger.javaapi.data.ContractId;
import com.daml.ledger.javaapi.data.CreatedEvent;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.DamlTextMap;
import com.daml.ledger.javaapi.data.ExerciseCommand;
import com.daml.ledger.javaapi.data.Identifier;
import com.daml.ledger.javaapi.data.Numeric;
import com.daml.ledger.javaapi.data.Party;
import com.daml.ledger.javaapi.data.Timestamp;
import com.daml.ledger.javaapi.data.Transaction;
import com.daml.ledger.javaapi.data.Value;
import com.daml.ledger.javaapi.data.Variant;
import de.makibytes.registerwerk.chain.api.CantonClientFactory;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.chain.api.CantonProperties;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.BondStatus;
import de.makibytes.registerwerk.deployment.api.DayCountConvention;
import de.makibytes.registerwerk.deployment.api.PaymentFrequency;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.internal.CantonIndexerProbe;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ApplicationEventPublisher;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The Canton path against a real participant: the registry package of {@code daml/} is built, uploaded to the
 * {@code indexer/canton} sandbox and driven by {@link CantonTokenService} and {@link CantonBondService}; a
 * holder moves units through the CIP-0056 transfer factory. The indexer is covered by
 * {@code CantonIndexerProbe}, which runs the real indexer on the same update stream.
 *
 * <p>Runs only with {@code CANTON_SANDBOX_IT=true} (CI sets it and fails if the test did not run). It builds
 * the DAR in a throwaway image; nothing is installed on the host. {@code CANTON_SANDBOX_IMAGE} may name an
 * already built {@code indexer/canton} image to skip downloading Canton again.
 */
@DisplayName("Canton: registry operations, a holder's CIP-0056 transfer and the bond lifecycle on a sandbox")
@Timeout(value = 20, unit = TimeUnit.MINUTES)
public class CantonSandboxIT {

    private static final Path DAML = Path.of("..", "daml");
    private static final Path SANDBOX = Path.of("..", "indexer", "canton");
    private static final String DAR = "registerwerk-registry-1.0.0.dar";

    private static GenericContainer<?> sandbox;
    private static CantonLedgerClient client;

    @BeforeAll
    static void buildDarAndStartSandbox() throws Exception {
        assumeTrue("true".equals(System.getenv("CANTON_SANDBOX_IT")), "CANTON_SANDBOX_IT is not set");
        Path dar = buildDar();
        String prebuilt = System.getenv("CANTON_SANDBOX_IMAGE");
        GenericContainer<?> container = prebuilt != null && !prebuilt.isBlank()
                ? new GenericContainer<>(DockerImageName.parse(prebuilt))
                : new GenericContainer<>(new ImageFromDockerfile()
                        .withFileFromPath("Dockerfile", SANDBOX.resolve("Dockerfile"))
                        .withFileFromPath("config/sandbox.conf", SANDBOX.resolve("config/sandbox.conf"))
                        .withFileFromPath("docker-entrypoint.sh", SANDBOX.resolve("docker-entrypoint.sh")));
        // World-readable: the sandbox runs as its own user, and a temp file is private to its creator.
        sandbox = container
                .withCopyFileToContainer(MountableFile.forHostPath(dar, 0644), "/dars/" + DAR)
                .withExposedPorts(5001, 5013)
                .waitingFor(Wait.forHttp("/readyz").forPort(5013).withStartupTimeout(Duration.ofMinutes(5)));
        sandbox.start();
        client = new CantonClientFactory(new CantonProperties()).createClient(
                "grpc://" + sandbox.getHost() + ":" + sandbox.getMappedPort(5001), "", "registerwerk", null);
        awaitPackage();
    }

    /** The sandbox reports ready before it has uploaded the DAR. */
    private static void awaitPackage() {
        String probe = client.allocateParty("Probe");
        Instant deadline = Instant.now().plus(Duration.ofMinutes(2));
        while (true) {
            try {
                client.activeContracts(probe, CantonRegistryModel.HOLDING);
                return;
            } catch (RuntimeException notYet) {
                if (Instant.now().isAfter(deadline) || !sandbox.isRunning()) {
                    throw new IllegalStateException("The registry package did not become available:\n"
                            + sandbox.getLogs(), notYet);
                }
                java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofSeconds(1).toNanos());
            }
        }
    }

    private static Path buildDar() throws Exception {
        try (GenericContainer<?> builder = new GenericContainer<>(new ImageFromDockerfile()
                .withFileFromClasspath("Dockerfile", "canton-build/Dockerfile"))) {
            for (String file : new String[]{"daml.yaml", "daml", "dars"}) {
                builder.withCopyFileToContainer(MountableFile.forHostPath(DAML.resolve(file)), "/daml/" + file);
            }
            builder.start();
            var build = builder.execInContainer("sh", "-c",
                    "cd /daml && (cd dars && sha256sum --check --strict SHA256SUMS) "
                            + "&& dpm install package 2>&1 && dpm build 2>&1");
            assertThat(build.getExitCode()).as(build.getStdout()).isZero();
            Path target = Files.createTempFile("registerwerk-registry", ".dar");
            builder.copyFileFromContainer("/daml/.daml/dist/" + DAR, target.toString());
            target.toFile().deleteOnExit();
            return target;
        }
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            client.close();
        }
        if (sandbox != null) {
            sandbox.stop();
        }
    }

    // ── Fixture ───────────────────────────────────────────────────────────────

    private final UUID chainId = UUID.randomUUID();
    private final Map<UUID, AssetDeployment> deployments = new LinkedHashMap<>();
    private final ChainConfig chain = new ChainConfig();
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final AssetDeploymentRepository deploymentRepository = mock(AssetDeploymentRepository.class);
    private final AssetLookupPort assets = mock(AssetLookupPort.class);
    private final AssetBondTermsRepository bondTerms = mock(AssetBondTermsRepository.class);
    private final BlockchainClientRegistry registry = mock(BlockchainClientRegistry.class);
    private final WalletSigner wallets = mock(WalletSigner.class);

    private CantonLedgerAccess ledger(String registryParty) {
        chain.setId(chainId);
        chain.setIdentifier("CANTON_DEVNET");
        chain.setChainType(ChainConfig.ChainType.CANTON);
        chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        chain.setEnabled(true);
        when(chains.findByEnabledTrue()).thenReturn(List.of(chain));
        when(chains.findById(chainId)).thenReturn(Optional.of(chain));
        when(registry.getCantonClientByIdentifier("CANTON_DEVNET")).thenReturn(client);
        when(wallets.cantonPartyForChain(chainId, WalletRole.DEPLOYER)).thenReturn(registryParty);
        when(deploymentRepository.findById(any()))
                .thenAnswer(call -> Optional.ofNullable(deployments.get(call.<UUID>getArgument(0))));
        ChainSubmissionExecutor direct = new ChainSubmissionExecutor() {
            @Override
            public <T> T execute(UUID chainConfigId, Supplier<T> submission) {
                return submission.get();
            }
        };
        return new CantonLedgerAccess(registry, chains, deploymentRepository, wallets, direct);
    }

    private AssetDeployment confirmed(UUID assetId, String instrumentAddress) {
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(UUID.randomUUID());
        deployment.setAssetId(assetId);
        deployment.setChainConfigId(chainId);
        deployment.setContractAddress(instrumentAddress);
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        deployment.setTokenDecimals(0);
        deployments.put(deployment.getId(), deployment);
        return deployment;
    }

    private void asset(UUID assetId, TokenStandard standard) {
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(assetId,
                "Canton Note 2030", "DE000A0000002", standard, "CANTON", "TESTNET", null, null, "ISSUED")));
    }

    private static <T> T await(java.util.concurrent.CompletableFuture<T> future) throws Exception {
        return future.get(2, TimeUnit.MINUTES);
    }

    // ── The token ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("issue, holder transfer through CIP-0056, corrections, pause and indexing")
    void registryTokenAndHolderTransfer() throws Exception {
        String registryParty = client.allocateParty("Registry");
        String alice = client.allocateParty("Alice");
        String bob = client.allocateParty("Bob");
        assertThat(client.isLocalParty(registryParty)).isTrue();
        assertThat(client.isLocalParty("Nobody::1220" + "00".repeat(32))).isFalse();

        CantonLedgerAccess ledger = ledger(registryParty);
        CantonTokenService token = new CantonTokenService(ledger, assets, mock(HolderBlockGate.class),
                mock(TravelRuleGate.class), mock(ApplicationEventPublisher.class));
        UUID assetId = UUID.randomUUID();
        asset(assetId, TokenStandard.CANTON_TOKEN);

        TokenDeploymentResult created = await(token.createInstrument(
                assetId, Network.TESTNET, registryParty, null, "SYSTEM"));
        assertThat(created.contractAddress()).isEqualTo(registryParty + "#" + assetId);
        assertThatThrownBy(() -> await(token.createInstrument(assetId, Network.TESTNET, registryParty, null, "x")))
                .hasStackTraceContaining("already holds the rules");
        AssetDeployment deployment = confirmed(assetId, created.contractAddress());
        UUID depId = deployment.getId();

        try (CantonIndexerProbe indexer = CantonIndexerProbe.start(chain, client, deployment)) {
            await(token.issue(depId, alice, new BigDecimal("100"), null, "x"));
            await(token.issue(depId, bob, BigDecimal.ONE, null, "x"));
            assertThat(units(token, depId)).containsExactlyInAnyOrder(tuple(alice, 100), tuple(bob, 1));

            // Alice's own transfer through the standard factory; bob accepts. (Test submissions carry the
            // registry too, for visibility; the Daml tests cover who may act alone.)
            String offer = holderTransfer(registryParty, deployment, token, alice, bob, 40);
            assertThat(token.holdings(depId)).anySatisfy(h -> assertThat(h.locked()).isTrue());
            accept(registryParty, deployment, offer, bob);
            assertThat(units(token, depId))
                    .containsExactlyInAnyOrder(tuple(alice, 60), tuple(bob, 40), tuple(bob, 1));

            String forty = holdingOf(token, depId, bob, 40);
            await(token.forceTransfer(depId, forty, alice, new BigDecimal("5"), "court order", null, "x"));
            await(token.freezeHolding(depId, holdingOf(token, depId, alice, 60), null, "x"));
            String frozen = holdingOf(token, depId, alice, 60);
            assertThat(token.holdings(depId)).filteredOn(h -> h.contractId().equals(frozen))
                    .singleElement().satisfies(h -> assertThat(h.frozen()).isTrue());
            await(token.unfreezeHolding(depId, frozen, null, "x"));
            await(token.burn(depId, holdingOf(token, depId, alice, 5), new BigDecimal("5"), "Einziehung", null, "x"));

            await(token.pauseInstrument(depId, null, "x"));
            assertThatThrownBy(() -> holderTransfer(registryParty, deployment, token, alice, bob, 1))
                    .hasStackTraceContaining("paused");
            await(token.unpauseInstrument(depId, null, "x"));
            assertThat(units(token, depId))
                    .containsExactlyInAnyOrder(tuple(alice, 60), tuple(bob, 35), tuple(bob, 1));

            assertThat(indexer.await(5))
                    .extracting(TokenTransfer::getEventType, TokenTransfer::getFromAddress,
                            TokenTransfer::getToAddress, t -> t.getAmount().intValueExact())
                    .containsExactly(
                            tuple(TokenTransfer.EventType.MINT, null, alice, 100),
                            tuple(TokenTransfer.EventType.MINT, null, bob, 1),
                            tuple(TokenTransfer.EventType.TRANSFER, alice, bob, 40),
                            tuple(TokenTransfer.EventType.TRANSFER, bob, alice, 5),
                            tuple(TokenTransfer.EventType.BURN, alice, null, 5));
            assertThat(indexer.status()).isEqualTo(IndexerState.IndexerStatus.ACTIVE);
        }
    }

    private static List<org.assertj.core.groups.Tuple> units(CantonTokenService token, UUID depId) {
        return token.holdings(depId).stream().map(h -> tuple(h.owner(), h.amount().intValueExact())).toList();
    }

    private static String holdingOf(CantonTokenService token, UUID depId, String owner, int amount) {
        return token.holdings(depId).stream()
                .filter(h -> h.owner().equals(owner) && h.amount().intValueExact() == amount)
                .findFirst().orElseThrow().contractId();
    }

    private static final Identifier TRANSFER_FACTORY = new Identifier(
            "#splice-api-token-transfer-instruction-v1", "Splice.Api.Token.TransferInstructionV1", "TransferFactory");
    private static final Identifier TRANSFER_INSTRUCTION = new Identifier(
            "#splice-api-token-transfer-instruction-v1", "Splice.Api.Token.TransferInstructionV1",
            "TransferInstruction");

    private static DamlRecord record(Object... labelsAndValues) {
        var fields = new java.util.ArrayList<DamlRecord.Field>();
        for (int i = 0; i < labelsAndValues.length; i += 2) {
            fields.add(new DamlRecord.Field((String) labelsAndValues[i], (Value) labelsAndValues[i + 1]));
        }
        return new DamlRecord(fields);
    }

    private static final DamlRecord NO_METADATA = record("values", DamlTextMap.of(Map.of()));

    /** The registry's choice context: the current rules and the receiver's eligibility. */
    private static DamlRecord extraArgs(String registryParty, CantonInstrument instrument, String receiver) {
        String rules = client.activeContracts(registryParty, CantonRegistryModel.INSTRUMENT_RULES).stream()
                .filter(c -> CantonRegistryModel.isInstrument(
                        c.arguments().getFieldsMap().get("instrumentId"), instrument))
                .findFirst().orElseThrow().contractId();
        String eligibility = client.activeContracts(registryParty, CantonRegistryModel.ELIGIBILITY).stream()
                .filter(c -> c.arguments().getFieldsMap().get("holder") instanceof Party party
                        && receiver.equals(party.getValue()))
                .findFirst().orElseThrow().contractId();
        return record(
                "context", record("values", DamlTextMap.of(Map.of(
                        "registerwerk.de/rules", new Variant("AV_ContractId", new ContractId(rules)),
                        "registerwerk.de/receiver-eligibility",
                        new Variant("AV_ContractId", new ContractId(eligibility))))),
                "meta", NO_METADATA);
    }

    private static String holderTransfer(String registryParty, AssetDeployment deployment, CantonTokenService token,
                                         String sender, String receiver, int amount) {
        CantonInstrument instrument = CantonInstrument.parse(deployment.getContractAddress());
        List<Value> inputs = token.holdings(deployment.getId()).stream()
                .filter(h -> h.owner().equals(sender) && !h.frozen() && !h.locked())
                .<Value>map(h -> new ContractId(h.contractId())).toList();
        String rules = client.activeContracts(registryParty, CantonRegistryModel.INSTRUMENT_RULES).stream()
                .filter(c -> CantonRegistryModel.isInstrument(
                        c.arguments().getFieldsMap().get("instrumentId"), instrument))
                .findFirst().orElseThrow().contractId();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        DamlRecord transfer = record(
                "sender", new Party(sender),
                "receiver", new Party(receiver),
                "amount", new Numeric(BigDecimal.valueOf(amount)),
                "instrumentId", CantonRegistryModel.instrumentId(instrument),
                "requestedAt", Timestamp.fromInstant(now.minus(1, ChronoUnit.MINUTES)),
                "executeBefore", Timestamp.fromInstant(now.plus(1, ChronoUnit.HOURS)),
                "inputHoldingCids", com.daml.ledger.javaapi.data.DamlList.of(inputs),
                "meta", NO_METADATA);
        Transaction committed = client.submit(List.of(sender, registryParty), List.of(new ExerciseCommand(
                TRANSFER_FACTORY, rules, "TransferFactory_Transfer", record(
                        "expectedAdmin", new Party(registryParty),
                        "transfer", transfer,
                        "extraArgs", extraArgs(registryParty, instrument, receiver)))));
        return committed.getEvents().stream()
                .filter(CreatedEvent.class::isInstance).map(CreatedEvent.class::cast)
                .filter(e -> e.getTemplateId().getEntityName().equals("RegisteredTransferOffer"))
                .findFirst().orElseThrow().getContractId();
    }

    private static void accept(String registryParty, AssetDeployment deployment, String offer, String receiver) {
        client.submit(List.of(receiver, registryParty), List.of(new ExerciseCommand(
                TRANSFER_INSTRUCTION, offer, "TransferInstruction_Accept", record(
                        "extraArgs", extraArgs(registryParty,
                                CantonInstrument.parse(deployment.getContractAddress()), receiver)))));
    }

    // ── The bond ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a floating-rate bond: rate fixing, coupon and redemption, with its positions as holdings")
    void bondLifecycle() throws Exception {
        String registryParty = client.allocateParty("BondRegistry");
        String issuer = client.allocateParty("Issuer");
        CantonLedgerAccess ledger = ledger(registryParty);
        CantonTokenService token = new CantonTokenService(ledger, assets, mock(HolderBlockGate.class),
                mock(TravelRuleGate.class), mock(ApplicationEventPublisher.class));
        CantonBondService bonds = new CantonBondService(
                ledger, assets, bondTerms, mock(ApplicationEventPublisher.class),
                de.makibytes.registerwerk.TestTransactions.executor());
        UUID assetId = UUID.randomUUID();
        asset(assetId, TokenStandard.DAML_BOND_FLOATING);
        AssetBondTerms terms = new AssetBondTerms();
        terms.setAssetId(assetId);
        terms.setFaceValue(new BigDecimal("1000"));
        terms.setCurrencyIso("EUR");
        terms.setIssueDate(LocalDate.of(2024, 1, 15));
        terms.setMaturityDate(LocalDate.of(2026, 1, 15));
        terms.setDayCount(DayCountConvention.ACT_360);
        terms.setPaymentFrequency(PaymentFrequency.QUARTERLY);
        terms.setReferenceRate("EURIBOR_3M");
        terms.setSpread(new BigDecimal("0.005"));
        terms.setCallable(false);
        when(bondTerms.findById(assetId)).thenReturn(Optional.of(terms));

        TokenDeploymentResult created = await(bonds.createFloatingBond(
                assetId, Network.TESTNET, issuer, null, null, "SYSTEM"));
        AssetDeployment deployment = confirmed(assetId, created.contractAddress());
        await(token.issue(deployment.getId(), issuer, new BigDecimal("10"), null, "x"));

        Instant fixing = LocalDate.of(2024, 4, 11).atStartOfDay(ZoneOffset.UTC).toInstant();
        assertThatThrownBy(() -> await(bonds.payCoupon(deployment.getId(), fixing, new BigDecimal("9.5"), null)))
                .hasStackTraceContaining("Rate must be fixed");
        await(bonds.fixFloatingRate(deployment.getId(), new BigDecimal("0.0391"), fixing, null));
        // Each choice replaced the bond contract; the next one finds the live one.
        await(bonds.payCoupon(deployment.getId(), fixing, new BigDecimal("9.5"), null));
        await(bonds.redeem(deployment.getId(),
                LocalDate.of(2026, 1, 15).atStartOfDay(ZoneOffset.UTC).toInstant(), null));
        assertThat(terms.getBondStatus()).isEqualTo(BondStatus.REDEEMED);

        String position = holdingOf(token, deployment.getId(), issuer, 10);
        await(token.burn(deployment.getId(), position, BigDecimal.TEN, "redeemed", null, "x"));
        assertThat(token.holdings(deployment.getId())).isEmpty();
    }
}
