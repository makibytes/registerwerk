package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.blockchain.api.NativeTransactionOutcome;
import de.makibytes.registerwerk.blockchain.internal.deploy.SorobanTokenService;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ExplorerUrlBuilder;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.internal.SoftwareEd25519Signer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.SorobanServer;
import org.stellar.sdk.StrKey;
import org.stellar.sdk.Transaction;
import org.stellar.sdk.TransactionBuilder;
import org.stellar.sdk.operations.InvokeHostFunctionOperation;
import org.stellar.sdk.responses.sorobanrpc.GetTransactionResponse;
import org.stellar.sdk.scval.Scv;
import org.stellar.sdk.xdr.SCVal;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Stellar path against a real network: the Soroban contracts of {@code contracts/soroban} are built,
 * uploaded to a local Stellar network, deployed by {@link SorobanTokenService}, used through the registry
 * account and indexed from Stellar RPC events.
 *
 * <p>Runs only with {@code STELLAR_QUICKSTART_IT=true} (CI sets it and fails if the test did not run): it
 * builds the contracts in a throwaway image and runs stellar/quickstart. Nothing is installed on the host.
 */
@DisplayName("Soroban token deployment, registry operations and indexing on a local Stellar network")
@Timeout(value = 15, unit = TimeUnit.MINUTES)
class StellarQuickstartIT {

    private static final DockerImageName QUICKSTART = DockerImageName.parse(
            "stellar/quickstart:latest@sha256:d44068b0032099bb3722c95f5ded46b715393a1a977edc56512aea79b44e3f8b");
    private static final Path SOROBAN = Path.of("..", "contracts", "soroban");
    private static final List<String> CONTRACTS = List.of(
            "registerwerk_rwa_token", "registerwerk_identity_allowlist", "registerwerk_compliance");

    private static GenericContainer<?> quickstart;
    private static String baseUrl;
    private static final Map<String, byte[]> wasm = new LinkedHashMap<>();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @BeforeAll
    static void buildContractsAndStartNetwork() throws Exception {
        assumeTrue("true".equals(System.getenv("STELLAR_QUICKSTART_IT")), "STELLAR_QUICKSTART_IT is not set");
        buildContracts();
        quickstart = new GenericContainer<>(QUICKSTART)
                .withCommand("--local")
                .withExposedPorts(8000)
                .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)));
        quickstart.start();
        baseUrl = "http://" + quickstart.getHost() + ":" + quickstart.getMappedPort(8000);
        await("Stellar RPC", () -> {
            try (SorobanServer server = new SorobanServer(baseUrl + "/rpc")) {
                return "healthy".equals(server.getHealth().getStatus());
            } catch (Exception notYet) {
                return false;
            }
        });
    }

    private static void buildContracts() throws Exception {
        try (GenericContainer<?> builder = new GenericContainer<>(new ImageFromDockerfile()
                .withFileFromClasspath("Dockerfile", "soroban-build/Dockerfile"))) {
            for (String file : new String[]{"Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "token",
                    "identity-allowlist", "compliance"}) {
                builder.withCopyFileToContainer(MountableFile.forHostPath(SOROBAN.resolve(file)), "/work/" + file);
            }
            builder.start();
            var build = builder.execInContainer("sh", "-c", "cd /work && stellar contract build --locked 2>&1");
            assertThat(build.getExitCode()).as(build.getStdout()).isZero();
            for (String contract : CONTRACTS) {
                Path target = Files.createTempFile(contract, ".wasm");
                builder.copyFileFromContainer("/work/target/wasm32v1-none/release/" + contract + ".wasm",
                        target.toString());
                wasm.put(contract, Files.readAllBytes(target));
                Files.delete(target);
            }
        }
    }

    @AfterAll
    static void stop() {
        if (quickstart != null) {
            quickstart.stop();
        }
    }

    @Test
    @DisplayName("deploy, issue, correct and index a Soroban token")
    void deploymentRegistryOperationsAndIndexing() throws Exception {
        KeyPair registry = funded();
        String alice = KeyPair.random().getAccountId();
        String bob = KeyPair.random().getAccountId();
        Map<String, String> wasmHashes = upload(registry);

        UUID chainId = UUID.randomUUID();
        UUID assetId = UUID.randomUUID();
        ChainConfig chain = new ChainConfig();
        chain.setId(chainId);
        chain.setIdentifier("STELLAR_TESTNET");
        chain.setChainType(ChainConfig.ChainType.STELLAR);
        chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        chain.setRpcUrl(baseUrl + "/rpc");
        chain.setEnabled(true);
        ChainConfigRepository chains = mock(ChainConfigRepository.class);
        when(chains.findById(chainId)).thenReturn(Optional.of(chain));
        when(chains.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STELLAR)).thenReturn(List.of(chain));
        WalletSigner wallets = mock(WalletSigner.class);
        when(wallets.stellarSignerForChain(eq(chainId), any()))
                .thenAnswer(call -> new SoftwareEd25519Signer(StrKey.decodeEd25519SecretSeed(registry.getSecretSeed())));
        AssetLookupPort assets = mock(AssetLookupPort.class);
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(assetId,
                "Stellar Bond 2030", "DE000A0000001", TokenStandard.SOROBAN_RWA, "STELLAR", "TESTNET", null, null,
                "ISSUED")));
        ChainSubmissionExecutor direct = new ChainSubmissionExecutor() {
            @Override
            public <T> T execute(UUID chainConfigId, Supplier<T> submission) {
                return submission.get();
            }
        };
        SorobanTokenService soroban = new SorobanTokenService(chains, wallets, direct, assets,
                wasmHashes.get("registerwerk_rwa_token"), wasmHashes.get("registerwerk_identity_allowlist"),
                wasmHashes.get("registerwerk_compliance"), 500_000_000L);

        var deployment = soroban.createToken(assetId, Network.TESTNET, registry.getAccountId())
                .get(5, TimeUnit.MINUTES);
        String token = deployment.contractAddress();
        assertThat(token).startsWith("C").hasSize(56);
        assertThat(soroban.transactionOutcome(chainId, deployment.txHash())).satisfies(outcome -> {
            assertThat(outcome.state()).isEqualTo(NativeTransactionOutcome.State.FINALIZED);
            assertThat(outcome.blockNumber()).isPositive();
            assertThat(outcome.blockHash()).hasSize(64);
        });
        assertThat(soroban.transactionOutcome(chainId, "00".repeat(32)).state())
                .isEqualTo(NativeTransactionOutcome.State.PENDING);
        assertThat(Scv.fromUint32(soroban.read(Network.TESTNET, token, "decimals", List.of())))
                .as("whole units").isZero();
        String allowlist = Scv.fromAddress(
                soroban.read(Network.TESTNET, token, "identity_verifier", List.of())).toString();

        SCVal operator = Scv.toAddress(registry.getAccountId());
        // A holder the registry has not allowlisted cannot receive units: the simulation refuses it.
        assertThatThrownBy(() -> soroban.invoke(Network.TESTNET, token, "mint",
                List.of(Scv.toAddress(alice), units(100), operator)).get(2, TimeUnit.MINUTES))
                .hasStackTraceContaining("refused the transaction in simulation");
        for (String holder : List.of(alice, bob)) {
            soroban.invoke(Network.TESTNET, allowlist, "allow", List.of(Scv.toAddress(holder), operator))
                    .get(2, TimeUnit.MINUTES);
        }
        soroban.invoke(Network.TESTNET, token, "mint", List.of(Scv.toAddress(alice), units(100), operator))
                .get(2, TimeUnit.MINUTES);
        soroban.invoke(Network.TESTNET, token, "forced_transfer",
                List.of(Scv.toAddress(alice), Scv.toAddress(bob), units(40), operator)).get(2, TimeUnit.MINUTES);
        soroban.invoke(Network.TESTNET, token, "burn", List.of(Scv.toAddress(bob), units(5), operator))
                .get(2, TimeUnit.MINUTES);
        assertThat(balance(soroban, token, alice)).isEqualTo(60);
        assertThat(balance(soroban, token, bob)).isEqualTo(35);
        assertThat(soroban.xlmBalanceStroops(baseUrl + "/rpc", registry.getAccountId())).isPositive();
        assertThat(soroban.xlmBalanceStroops(baseUrl + "/rpc", alice)).isEqualTo(BigInteger.ZERO);

        assertThat(index(chain, assetId, token))
                .extracting(TokenTransfer::getEventType, TokenTransfer::getFromAddress, TokenTransfer::getToAddress,
                        t -> t.getAmount().intValueExact())
                .containsExactly(
                        tuple(TokenTransfer.EventType.MINT, null, alice, 100),
                        tuple(TokenTransfer.EventType.TRANSFER, alice, bob, 40),
                        tuple(TokenTransfer.EventType.BURN, bob, null, 5));

        registerAdminControls(soroban, token, allowlist, alice);
    }

    /**
     * What TokenAdminService sends on Stellar: allowlist, a mint to an allowlisted holder, a Sperrvermerk freeze and
     * its lifting, a forced transfer and the removal from the allowlist, signed by the registry account.
     */
    private static void registerAdminControls(SorobanTokenService soroban, String token, String allowlist,
            String firstHolder) throws Exception {
        UUID depId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(depId);
        deployment.setChain(Chain.STELLAR);
        deployment.setNetwork(Network.TESTNET);
        deployment.setContractAddress(token);
        AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
        when(deployments.findById(depId)).thenReturn(Optional.of(deployment));
        var admin = new de.makibytes.registerwerk.blockchain.internal.deploy.SorobanTokenAdminService(
                deployments, soroban);

        String carol = KeyPair.random().getAccountId();
        assertThat(admin.whitelist(depId, carol).get(2, TimeUnit.MINUTES)).hasSize(64);
        assertThat(Scv.fromBoolean(soroban.read(Network.TESTNET, allowlist, "is_allowed",
                List.of(Scv.toAddress(carol))))).isTrue();
        assertThat(admin.mint(depId, carol, BigInteger.valueOf(7)).get(2, TimeUnit.MINUTES)).hasSize(64);
        assertThat(balance(soroban, token, carol)).isEqualTo(7);

        admin.setAddressFrozen(depId, carol, true).get(2, TimeUnit.MINUTES);
        assertThat(Scv.fromBoolean(soroban.read(Network.TESTNET, token, "is_frozen",
                List.of(Scv.toAddress(carol))))).isTrue();
        admin.setAddressFrozen(depId, carol, false).get(2, TimeUnit.MINUTES);
        assertThat(Scv.fromBoolean(soroban.read(Network.TESTNET, token, "is_frozen",
                List.of(Scv.toAddress(carol))))).isFalse();

        admin.forcedTransfer(depId, carol, firstHolder, BigInteger.valueOf(3)).get(2, TimeUnit.MINUTES);
        assertThat(balance(soroban, token, carol)).isEqualTo(4);
        assertThat(balance(soroban, token, firstHolder)).isEqualTo(63);

        admin.removeFromWhitelist(depId, carol).get(2, TimeUnit.MINUTES);
        assertThat(Scv.fromBoolean(soroban.read(Network.TESTNET, allowlist, "is_allowed",
                List.of(Scv.toAddress(carol))))).isFalse();
    }

    private static SCVal units(long amount) {
        return Scv.toInt128(BigInteger.valueOf(amount));
    }

    private static long balance(SorobanTokenService soroban, String token, String account) {
        return Scv.fromInt128(soroban.read(Network.TESTNET, token, "balance", List.of(Scv.toAddress(account))))
                .longValueExact();
    }

    /** One pass of the real indexer against the node, with its writes captured. */
    private static List<TokenTransfer> index(ChainConfig chain, UUID assetId, String token) {
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(UUID.randomUUID());
        deployment.setAssetId(assetId);
        deployment.setContractAddress(token);
        AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
        when(deployments.findByChainAndNetwork(Chain.STELLAR, Network.TESTNET)).thenReturn(List.of(deployment));
        IndexerStateRepository states = mock(IndexerStateRepository.class);
        when(states.save(any())).thenAnswer(call -> call.getArgument(0));
        TokenTransferRepository transfers = mock(TokenTransferRepository.class);
        IndexerDeploymentCursorRepository cursors = mock(IndexerDeploymentCursorRepository.class);
        new StellarTransferSyncService(mock(ChainConfigRepository.class), states, transfers, deployments, cursors,
                new IndexerSyncSupport(mock(PlatformTransactionManager.class), states), new ExplorerUrlBuilder())
                .syncChain(chain);
        ArgumentCaptor<TokenTransfer> saved = ArgumentCaptor.forClass(TokenTransfer.class);
        verify(transfers, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(t -> {
            assertThat(t.getAssetId()).isEqualTo(assetId);
            assertThat(t.getOccurredAt()).isNotNull();
            assertThat(t.getAmount()).isGreaterThan(BigDecimal.ZERO);
        });
        verify(cursors).save(any());
        return saved.getAllValues();
    }

    /** Uploads the contract codes, which an operator does once per network with {@code stellar contract upload}. */
    private static Map<String, String> upload(KeyPair source) throws Exception {
        Map<String, String> hashes = new LinkedHashMap<>();
        try (SorobanServer server = new SorobanServer(baseUrl + "/rpc")) {
            var passphrase = new org.stellar.sdk.Network(server.getNetwork().getPassphrase());
            for (var contract : wasm.entrySet()) {
                Transaction unsigned = new TransactionBuilder(server.getAccount(source.getAccountId()), passphrase)
                        .setBaseFee(Transaction.MIN_BASE_FEE).setTimeout(60)
                        .addOperation(InvokeHostFunctionOperation
                                .uploadContractWasmOperationBuilder(contract.getValue()).build())
                        .build();
                Transaction prepared = server.prepareTransaction(unsigned);
                prepared.sign(source);
                String txHash = server.sendTransaction(prepared).getHash();
                await("upload of " + contract.getKey(), () -> {
                    try {
                        var status = server.getTransaction(txHash).getStatus();
                        assertThat(status).isNotEqualTo(GetTransactionResponse.GetTransactionStatus.FAILED);
                        return status == GetTransactionResponse.GetTransactionStatus.SUCCESS;
                    } catch (RuntimeException e) {
                        return false;
                    }
                });
                hashes.put(contract.getKey(), HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(contract.getValue())));
            }
        }
        assertThat(hashes.values()).doesNotHaveDuplicates();
        return hashes;
    }

    private static KeyPair funded() throws Exception {
        KeyPair pair = KeyPair.random();
        // Friendbot starts a little after the RPC.
        await("friendbot", () -> {
            try {
                HttpResponse<Void> response = HTTP.send(HttpRequest.newBuilder(
                        URI.create(baseUrl + "/friendbot?addr=" + pair.getAccountId())).build(),
                        HttpResponse.BodyHandlers.discarding());
                return response.statusCode() == 200;
            } catch (Exception e) {
                return false;
            }
        });
        return pair;
    }

    private static void await(String what, Supplier<Boolean> ready) {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(3));
        while (Instant.now().isBefore(deadline)) {
            if (ready.get()) {
                return;
            }
            LockSupport.parkNanos(Duration.ofSeconds(1).toNanos());
        }
        throw new AssertionError("Timed out waiting for " + what);
    }
}
