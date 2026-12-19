package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.blockchain.api.StarknetFinalityReader;
import de.makibytes.registerwerk.blockchain.api.StarknetFinalityReader.State;
import de.makibytes.registerwerk.blockchain.internal.deploy.StarknetAccountKeysImpl;
import de.makibytes.registerwerk.blockchain.internal.deploy.StarknetTokenService;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ExplorerUrlBuilder;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.finality.api.BlockFinalityFeed;
import de.makibytes.registerwerk.finality.api.BlockFinalityPort;
import de.makibytes.registerwerk.finality.api.ChainEffectRecorder;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.wallet.api.StarknetAccountKeys;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.internal.SoftwareStarkSigner;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Starknet path against a real node: an operator wallet's account is funded and deployed, both Cairo
 * token classes are deployed through the Universal Deployer Contract, units are issued and moved, and the
 * indexer books the transfers. A node accepts a transaction only if its hash, signature, fee bounds and
 * calldata are right, which no unit test with a mocked node can show.
 *
 * <p>Runs only with {@code STARKNET_DEVNET_IT=true} (CI sets it and fails if the test did not run): it builds
 * a throwaway image with the pinned Cairo tools and starts starknet-devnet. Nothing is installed on the host.
 */
@DisplayName("Starknet accounts, deployments and indexing on starknet-devnet")
@Timeout(value = 10, unit = TimeUnit.MINUTES)
class StarknetDevnetIT {

    private static final DockerImageName DEVNET = DockerImageName.parse(
            "shardlabs/starknet-devnet-rs:0.12.0@sha256:6f1c521b5a9cc313959b0e4f92b49a8af186a108d608fdcdc88186eaf8f520a0")
            .asCompatibleSubstituteFor("starknet-devnet");
    private static final Path CAIRO = Path.of("..", "contracts", "cairo");

    private static org.testcontainers.containers.Network network;
    private static GenericContainer<?> devnet;
    private static String rpcUrl;
    private static String accountClassHash;
    private static String erc20ClassHash;
    private static String erc3525ClassHash;
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeAll
    static void startDevnetAndDeclareClasses() throws Exception {
        assumeTrue("true".equals(System.getenv("STARKNET_DEVNET_IT")), "STARKNET_DEVNET_IT is not set");
        network = org.testcontainers.containers.Network.newNetwork();
        devnet = new GenericContainer<>(DEVNET)
                .withNetwork(network).withNetworkAliases("devnet")
                .withExposedPorts(5050).withCommand("--seed", "0")
                .waitingFor(Wait.forHttp("/is_alive").forPort(5050));
        devnet.start();
        rpcUrl = "http://" + devnet.getHost() + ":" + devnet.getMappedPort(5050) + "/rpc";

        JsonNode funded = rpc("devnet_getPredeployedAccounts", "{}").path(0);
        accountClassHash = rpc("starknet_getClassHashAt",
                "[\"latest\",\"" + funded.path("address").asString() + "\"]").asString();
        declareTokenClasses(funded.path("address").asString(), funded.path("private_key").asString());
    }

    /** Declares what an operator declares once per network (docs/blockchains/starknet-stellar.md). */
    private static void declareTokenClasses(String account, String privateKey) throws Exception {
        try (GenericContainer<?> tools = new GenericContainer<>(new ImageFromDockerfile()
                .withFileFromClasspath("Dockerfile", "starknet-devnet/Dockerfile"))
                .withNetwork(network)) {
            for (String file : new String[]{"src", "Scarb.toml", "Scarb.lock"}) {
                tools.withCopyFileToContainer(MountableFile.forHostPath(CAIRO.resolve(file)), "/work/" + file);
            }
            tools.start();
            String url = "http://devnet:5050/rpc";
            run(tools, "scarb build");
            run(tools, "sncast account import --silent --name devnet --type oz --address " + account
                    + " --class-hash " + accountClassHash + " --private-key " + privateKey + " --url " + url);
            erc20ClassHash = declare(tools, "EwpgERC20", url);
            erc3525ClassHash = declare(tools, "EwpgERC3525", url);
        }
    }

    private static String declare(GenericContainer<?> tools, String contract, String url) throws Exception {
        String output = run(tools, "sncast --account devnet --json declare --contract-name " + contract
                + " --url " + url);
        Matcher hash = Pattern.compile("\"class_hash\":\"(0x[0-9a-f]+)\"").matcher(output);
        assertThat(hash.find()).as(output).isTrue();
        return hash.group(1);
    }

    private static String run(GenericContainer<?> tools, String command) throws Exception {
        Container.ExecResult result = tools.execInContainer("sh", "-c", "cd /work && " + command);
        assertThat(result.getExitCode()).as(command + "\n" + result.getStdout() + result.getStderr()).isZero();
        return result.getStdout();
    }

    @AfterAll
    static void stop() {
        if (devnet != null) {
            devnet.stop();
        }
        if (network != null) {
            network.close();
        }
    }

    @Test
    @DisplayName("operator account, both token deployments, issuance, a transfer and its indexing")
    void accountDeploymentTransferAndIndexing() throws Exception {
        StarknetAccountKeys.Key operator = new StarknetAccountKeysImpl(accountClassHash).generate();
        UUID chainId = UUID.randomUUID();
        ChainConfig chain = new ChainConfig();
        chain.setId(chainId);
        chain.setIdentifier("STARKNET_SEPOLIA");
        chain.setChainType(ChainConfig.ChainType.STARKNET);
        chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        chain.setRpcUrl(rpcUrl);
        chain.setEnabled(true);
        ChainConfigRepository chains = mock(ChainConfigRepository.class);
        when(chains.findById(chainId)).thenReturn(Optional.of(chain));
        when(chains.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STARKNET)).thenReturn(List.of(chain));
        WalletSigner wallets = mock(WalletSigner.class);
        when(wallets.starknetSignerForChain(eq(chainId), any()))
                .thenReturn(new SoftwareStarkSigner(operator.privateKey(), new StarknetAccountKeysImpl("")));
        when(wallets.chainAddressForWallet(eq(chainId), any())).thenReturn(operator.accountAddress());
        ChainSubmissionExecutor direct = new ChainSubmissionExecutor() {
            @Override
            public <T> T execute(UUID chainConfigId, Supplier<T> submission) {
                return submission.get();
            }
        };
        BigInteger ceiling = BigInteger.TEN.pow(20);
        StarknetTokenService tokens = new StarknetTokenService(chains, wallets, JSON, erc20ClassHash,
                erc3525ClassHash, accountClassHash, ceiling, direct,
                capabilities());

        // The account pays for its own deployment: unfunded, nothing can be sent.
        assertThat(tokens.accountStatus(chainId).deployed()).isFalse();
        assertThatThrownBy(() -> tokens.deployAccount(chainId).get(2, TimeUnit.MINUTES))
                .hasStackTraceContaining("Starknet DEPLOY_ACCOUNT");
        rpc("devnet_mint", "{\"address\":\"" + operator.accountAddress()
                + "\",\"amount\":1000000000000000000000,\"unit\":\"FRI\"}");
        assertThat(tokens.strkBalanceFri(rpcUrl, operator.accountAddress()))
                .isEqualTo(BigInteger.TEN.pow(21));

        var account = tokens.deployAccount(chainId).get(2, TimeUnit.MINUTES);
        awaitSuccess(account.txHash());
        assertThat(tokens.accountStatus(chainId).deployed()).isTrue();

        // A ceiling below the estimate stops the transaction before it is sent.
        StarknetTokenService frugal = new StarknetTokenService(chains, wallets, JSON, erc20ClassHash,
                erc3525ClassHash, accountClassHash, BigInteger.ONE, direct,
                capabilities());
        assertThatThrownBy(() -> frugal.createCairoErc20(UUID.randomUUID(), Network.TESTNET,
                operator.accountAddress()).get(2, TimeUnit.MINUTES))
                .hasStackTraceContaining("above the configured ceiling");

        UUID assetId = UUID.randomUUID();
        var erc20 = tokens.createCairoErc20(assetId, Network.TESTNET, operator.accountAddress())
                .get(2, TimeUnit.MINUTES);
        awaitSuccess(erc20.txHash());
        assertThat(classAt(erc20.contractAddress())).as("deployed at the precomputed address")
                .isEqualTo(felt(erc20ClassHash));
        assertThat(call(erc20.contractAddress(), "decimals")).as("whole units").containsExactly(BigInteger.ZERO);

        var erc3525 = tokens.createCairoErc3525(UUID.randomUUID(), Network.TESTNET, operator.accountAddress())
                .get(2, TimeUnit.MINUTES);
        awaitSuccess(erc3525.txHash());
        assertThat(classAt(erc3525.contractAddress())).isEqualTo(felt(erc3525ClassHash));

        BigInteger holder = BigInteger.valueOf(0x1234);
        BigInteger registry = felt(operator.accountAddress());
        for (var step : List.of(
                new Object[]{"whitelist", List.of(registry)},
                new Object[]{"whitelist", List.of(holder)},
                new Object[]{"mint", List.of(registry, BigInteger.valueOf(100), BigInteger.ZERO)},
                new Object[]{"transfer", List.of(holder, BigInteger.valueOf(40), BigInteger.ZERO)})) {
            @SuppressWarnings("unchecked")
            List<BigInteger> arguments = (List<BigInteger>) step[1];
            awaitSuccess(tokens.invoke(Network.TESTNET, erc20.contractAddress(), (String) step[0], arguments)
                    .get(2, TimeUnit.MINUTES));
        }
        assertThat(call(erc20.contractAddress(), "balance_of", holder))
                .containsExactly(BigInteger.valueOf(40), BigInteger.ZERO);

        // The transaction poller's view: included on L2, final once accepted on L1, unknown hashes pending.
        assertThat(finality(tokens, chainId, erc20.txHash()).state()).isEqualTo(State.INCLUDED);
        assertThat(finality(tokens, chainId, "0x1234").state()).isEqualTo(State.PENDING);
        rpc("devnet_acceptOnL1", "{\"starting_block_id\":\"latest\"}");
        assertThat(finality(tokens, chainId, erc20.txHash())).satisfies(result -> {
            assertThat(result.state()).isEqualTo(State.FINALIZED);
            assertThat(result.blockNumber()).isPositive();
            assertThat(result.blockHash()).startsWith("0x");
        });

        assertThat(index(chain, assetId, erc20.contractAddress()))
                .extracting(TokenTransfer::getEventType, t -> t.getAmount().intValue(), TokenTransfer::getToAddress)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(TokenTransfer.EventType.MINT, 100,
                                "0x" + registry.toString(16)),
                        org.assertj.core.groups.Tuple.tuple(TokenTransfer.EventType.TRANSFER, 40,
                                "0x" + holder.toString(16)));

        registerAdminControls(tokens, chain, erc20.contractAddress(), holder);
    }

    /**
     * What TokenAdminService sends on Starknet: whitelist, a mint to a whitelisted holder, a Sperrvermerk freeze and
     * its lifting, and a forced transfer, through the registry's real STARK-signed invokes.
     */
    private static void registerAdminControls(StarknetTokenService tokens, ChainConfig chain, String token,
            BigInteger firstHolder) throws Exception {
        UUID depId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(depId);
        deployment.setChain(Chain.STARKNET);
        deployment.setNetwork(Network.TESTNET);
        deployment.setContractAddress(token);
        AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
        when(deployments.findById(depId)).thenReturn(Optional.of(deployment));
        ChainConfigRepository chains = mock(ChainConfigRepository.class);
        when(chains.findByIdentifierStartingWith("STARKNET_")).thenReturn(List.of(chain));
        var admin = new de.makibytes.registerwerk.blockchain.internal.deploy.StarknetErc20AdminService(
                deployments, chains, tokens);

        BigInteger investor = BigInteger.valueOf(0x5678);
        String investorAddress = "0x" + investor.toString(16);
        String whitelisted = admin.whitelist(depId, investorAddress).get(2, TimeUnit.MINUTES);
        admin.awaitAccepted(depId, whitelisted);
        awaitSuccess(whitelisted);
        awaitSuccess(admin.mint(depId, investorAddress, BigInteger.valueOf(7)).get(2, TimeUnit.MINUTES));
        assertThat(call(token, "balance_of", investor)).containsExactly(BigInteger.valueOf(7), BigInteger.ZERO);

        awaitSuccess(admin.freezeAddress(depId, investorAddress, "court order").get(2, TimeUnit.MINUTES));
        assertThat(call(token, "is_frozen", investor)).containsExactly(BigInteger.ONE);
        awaitSuccess(admin.unfreezeAddress(depId, investorAddress).get(2, TimeUnit.MINUTES));
        assertThat(call(token, "is_frozen", investor)).containsExactly(BigInteger.ZERO);

        awaitSuccess(admin.forcedTransfer(depId, investorAddress, "0x" + firstHolder.toString(16),
                BigInteger.valueOf(3), "BaFin 4711").get(2, TimeUnit.MINUTES));
        assertThat(call(token, "balance_of", investor)).containsExactly(BigInteger.valueOf(4), BigInteger.ZERO);
        assertThat(call(token, "balance_of", firstHolder)).containsExactly(BigInteger.valueOf(43), BigInteger.ZERO);

        awaitSuccess(admin.removeFromWhitelist(depId, investorAddress).get(2, TimeUnit.MINUTES));
        assertThat(call(token, "is_whitelisted", investor)).containsExactly(BigInteger.ZERO);
    }

    private static StarknetFinalityReader.Result finality(StarknetTokenService tokens, UUID chainId, String hash)
            throws Exception {
        // The reader the poller is wired with; its implementation is package-private.
        var constructor = Class.forName(
                "de.makibytes.registerwerk.blockchain.internal.deploy.StarknetFinalityReaderImpl")
                .getDeclaredConstructor(StarknetTokenService.class);
        constructor.setAccessible(true);
        return ((StarknetFinalityReader) constructor.newInstance(tokens)).read(chainId, hash);
    }

    /** One pass of the real indexer over the chain, with the persistence it writes to captured. */
    private static List<TokenTransfer> index(ChainConfig chain, UUID assetId, String contractAddress) {
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(UUID.randomUUID());
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.STARKNET);
        deployment.setNetwork(Network.TESTNET);
        deployment.setContractAddress(contractAddress);
        AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
        when(deployments.findByChainAndNetwork(Chain.STARKNET, Network.TESTNET)).thenReturn(List.of(deployment));
        IndexerStateRepository states = mock(IndexerStateRepository.class);
        when(states.save(any())).thenAnswer(call -> call.getArgument(0));
        TokenTransferRepository transfers = mock(TokenTransferRepository.class);
        ReorgGuard reorgGuard = new ReorgGuard(transfers, mock(BlockFinalityFeed.class),
                mock(BlockFinalityPort.class), mock(ChainEffectRecorder.class), new SimpleMeterRegistry());
        StarknetTransferSyncService sync = new StarknetTransferSyncService(mock(ChainConfigRepository.class),
                states, transfers, deployments, new ExplorerUrlBuilder(), RestClient.builder(), reorgGuard,
                new IndexerSyncSupport(mock(PlatformTransactionManager.class), states),
                BulkheadRegistry.ofDefaults());

        sync.syncChain(chain);

        ArgumentCaptor<TokenTransfer> saved = ArgumentCaptor.forClass(TokenTransfer.class);
        verify(transfers, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(t -> {
            assertThat(t.getAssetId()).isEqualTo(assetId);
            assertThat(t.getOccurredAt()).isNotNull();
            assertThat(t.getAmount()).isGreaterThan(BigDecimal.ZERO);
        });
        // Fee transfers are events of the STRK token, not of this contract.
        return saved.getAllValues();
    }

    private static void awaitSuccess(String txHash) throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(1));
        while (Instant.now().isBefore(deadline)) {
            JsonNode response = send("starknet_getTransactionReceipt", "[\"" + txHash + "\"]");
            if (response.has("result")) {
                JsonNode receipt = response.path("result");
                assertThat(receipt.path("execution_status").asString())
                        .as(receipt.path("revert_reason").asString("")).isEqualTo("SUCCEEDED");
                return;
            }
            LockSupport.parkNanos(Duration.ofMillis(250).toNanos());
        }
        throw new AssertionError("No receipt for " + txHash);
    }

    private static BigInteger classAt(String address) throws Exception {
        return felt(rpc("starknet_getClassHashAt", "[\"latest\",\"" + address + "\"]").asString());
    }

    private static List<BigInteger> call(String contract, String entryPoint, BigInteger... args) throws Exception {
        StringBuilder calldata = new StringBuilder();
        for (BigInteger arg : args) {
            calldata.append(calldata.isEmpty() ? "" : ",").append("\"0x").append(arg.toString(16)).append('"');
        }
        JsonNode result = rpc("starknet_call", "[{\"contract_address\":\"" + contract
                + "\",\"entry_point_selector\":\"0x" + StarknetTokenService.starknetKeccak(entryPoint).toString(16)
                + "\",\"calldata\":[" + calldata + "]},\"latest\"]");
        return result.valueStream().map(v -> felt(v.asString())).toList();
    }

    private static BigInteger felt(String hex) {
        return StarknetTokenService.parseHexFelt(hex);
    }

    private static JsonNode rpc(String method, String params) throws Exception {
        JsonNode response = send(method, params);
        assertThat(response.has("error")).as(method + ": " + response).isFalse();
        return response.path("result");
    }

    private static JsonNode send(String method, String params) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(rpcUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method
                        + "\",\"params\":" + params + "}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(response.body());
    }

    /** No capability records a class hash: the deployment-wide property applies, as before the registry existed. */
    private static de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities capabilities() {
        de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities capabilities =
                org.mockito.Mockito.mock(de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities.class);
        when(capabilities.accountClassHash(any(), any())).thenReturn(java.util.Optional.empty());
        return capabilities;
    }
}
