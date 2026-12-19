package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.SolanaProperties;
import de.makibytes.registerwerk.blockchain.internal.SolanaTokenAdminService;
import de.makibytes.registerwerk.blockchain.internal.SolanaTokenAdminService.TokenAccountState;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.internal.SoftwareEd25519Signer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.core.TransactionInstruction;
import org.p2p.solanaj.rpc.types.config.Commitment;
import org.p2p.solanaj.rpc.RpcClient;
import org.p2p.solanaj.rpc.RpcException;
import org.p2p.solanaj.rpc.types.AccountInfo;

import java.io.IOException;
import java.math.BigInteger;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The Solana mints and registry controls against a real validator with the Token-2022 program: what the
 * byte-level golden test cannot show, namely that the cluster accepts the transactions and enforces the
 * compliance model.
 *
 * <p>Runs only when {@code SOLANA_TEST_VALIDATOR} names a {@code solana-test-validator} binary; CI installs
 * a pinned release and fails if this test did not run.
 */
@DisplayName("Solana mints and registry controls on solana-test-validator")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class SolanaTokenValidatorIT {

    /** The ristretto255 base point: any valid ElGamal public key will do as auditor. */
    private static final String AUDITOR_KEY = "e2f2ae0a6abc4e71a884a961c500515f58e30b6aa582dd8db6a65945e08d2d76";

    @TempDir
    private static Path ledger;

    private static Process validator;
    private static RpcClient client;
    private static final Account REGISTRY = new Account();

    @BeforeAll
    static void startValidator() throws Exception {
        String binary = System.getenv("SOLANA_TEST_VALIDATOR");
        assumeTrue(binary != null && !binary.isBlank(), "SOLANA_TEST_VALIDATOR is not set");
        int rpcPort = freePort();
        Path log = ledger.resolve("validator.log");
        validator = new ProcessBuilder(binary, "--reset", "--quiet", "--ledger", ledger.resolve("data").toString(),
                "--rpc-port", String.valueOf(rpcPort), "--faucet-port", String.valueOf(freePort()))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        client = new RpcClient("http://127.0.0.1:" + rpcPort);

        Instant deadline = Instant.now().plus(Duration.ofMinutes(2));
        while (true) {
            if (!validator.isAlive()) {
                throw new IllegalStateException("solana-test-validator exited:\n" + Files.readString(log));
            }
            try {
                if (client.getApi().getHealth()) {
                    break;
                }
            } catch (RpcException | RuntimeException notYetUp) {
                if (Instant.now().isAfter(deadline)) {
                    throw new IllegalStateException("solana-test-validator did not become healthy", notYetUp);
                }
            }
            pause();
        }
        await(client.getApi().requestAirdrop(REGISTRY.getPublicKey(), 100_000_000_000L));
    }

    @AfterAll
    static void stopValidator() throws InterruptedException {
        if (validator != null) {
            validator.destroy();
            if (!validator.waitFor(30, TimeUnit.SECONDS)) {
                validator.destroyForcibly();
            }
        }
    }

    @Test
    @DisplayName("BOND: frozen by default; thaw admits; corrections work on frozen accounts; pause stops them")
    void bondLifecycle() throws Exception {
        Registry registry = new Registry(TokenStandard.SPL_2022_BOND);
        PublicKey mint = registry.mint;

        AccountInfo mintAccount = account(mint);
        assertThat(mintAccount.getValue().getOwner()).isEqualTo(Token2022.PROGRAM_ID.toBase58());
        assertThat(mintAccount.getDecodedData()).hasSize(SplExtensionSet.BOND.mintAccountSize()
                + Token2022.tokenMetadataLength("Validator Bond", "DE000A0000001",
                "urn:registerwerk:asset:" + registry.assetId));
        assertThat(mintAccount.getDecodedData()[44]).as("decimals").isZero();

        PublicKey alice = new Account().getPublicKey();
        PublicKey bob = new Account().getPublicKey();
        String aliceTokens = Token2022.associatedTokenAddress(alice, mint, Token2022.PROGRAM_ID).toBase58();
        String bobTokens = Token2022.associatedTokenAddress(bob, mint, Token2022.PROGRAM_ID).toBase58();
        send(Token2022.createAssociatedTokenIdempotent(REGISTRY.getPublicKey(), bob, mint, Token2022.PROGRAM_ID));

        // Frozen by default: nothing can arrive at an account the registry has not admitted.
        assertThat(registry.state(bobTokens).frozen()).isTrue();
        TransactionInstruction toFrozen = Token2022.mintToChecked(Token2022.PROGRAM_ID, mint,
                new PublicKey(bobTokens), REGISTRY.getPublicKey(), BigInteger.ONE, 0);
        // Whether the cluster refuses the transaction at preflight or only fails it on-chain depends on the
        // validator's configuration; either way the frozen account must stay empty.
        try {
            send(toFrozen);
        } catch (RpcException expected) {
            // refused at preflight
        }
        assertThat(registry.state(bobTokens).publicBalance()).as("a frozen account receives nothing")
                .isEqualTo(BigInteger.ZERO);
        assertThatThrownBy(() -> registry.admin.mintToHolder(registry.deploymentId, bob.toBase58(), BigInteger.ONE))
                .isInstanceOf(ComplianceGateException.class);

        // Issuing to a new holder creates the account, admits it and mints in one transaction.
        await(registry.admin.mintToHolder(registry.deploymentId, alice.toBase58(), BigInteger.valueOf(900)));
        await(registry.admin.mintToHolder(registry.deploymentId, alice.toBase58(), BigInteger.valueOf(100)));
        assertThat(registry.state(aliceTokens)).satisfies(s -> {
            assertThat(s.owner()).isEqualTo(alice.toBase58());
            assertThat(s.publicBalance()).isEqualTo(BigInteger.valueOf(1000));
            assertThat(s.frozen()).isFalse();
        });
        assertThatThrownBy(() -> registry.admin.mintToHolder(registry.deploymentId, aliceTokens, BigInteger.ONE))
                .as("a token account is not a wallet").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.admin.thawTokenAccount(registry.deploymentId, bobTokens, alice.toBase58()))
                .isInstanceOf(ComplianceGateException.class);
        await(registry.admin.freezeTokenAccount(registry.deploymentId, aliceTokens));

        // §24: from a frozen account to a never-admitted (frozen) one; both stay frozen afterwards.
        await(registry.admin.permanentDelegateTransfer(
                registry.deploymentId, aliceTokens, bobTokens, bob.toBase58(), BigInteger.valueOf(300)));
        assertThat(registry.state(aliceTokens)).satisfies(s -> {
            assertThat(s.publicBalance()).isEqualTo(BigInteger.valueOf(700));
            assertThat(s.frozen()).isTrue();
        });
        assertThat(registry.state(bobTokens)).satisfies(s -> {
            assertThat(s.publicBalance()).isEqualTo(BigInteger.valueOf(300));
            assertThat(s.frozen()).isTrue();
        });

        // §26
        await(registry.admin.permanentDelegateBurn(registry.deploymentId, aliceTokens, BigInteger.valueOf(100)));
        assertThat(registry.state(aliceTokens).publicBalance()).isEqualTo(BigInteger.valueOf(600));

        await(registry.admin.pause(registry.deploymentId));
        // Refused at preflight (an exception) or failed on-chain: either way a paused token burns nothing.
        try {
            await(registry.admin.permanentDelegateBurn(registry.deploymentId, aliceTokens, BigInteger.ONE));
        } catch (IllegalStateException expected) {
            // refused at preflight
        }
        assertThat(registry.state(aliceTokens).publicBalance()).as("a paused token burns nothing")
                .isEqualTo(BigInteger.valueOf(600));
        await(registry.admin.resume(registry.deploymentId));
        await(registry.admin.permanentDelegateBurn(registry.deploymentId, aliceTokens, BigInteger.ONE));
        assertThat(registry.state(aliceTokens).publicBalance()).isEqualTo(BigInteger.valueOf(599));
    }

    @Test
    @DisplayName("CONFIDENTIAL: the cluster accepts the mint")
    void confidentialMint() throws Exception {
        Registry registry = new Registry(TokenStandard.SPL_2022_CONFIDENTIAL);

        assertThat(account(registry.mint).getDecodedData()).hasSize(SplExtensionSet.CONFIDENTIAL.mintAccountSize()
                + Token2022.tokenMetadataLength("Validator Bond", "DE000A0000001",
                "urn:registerwerk:asset:" + registry.assetId));
    }

    @Test
    @DisplayName("plain SPL_2022 and classic SPL: mints are created; the freeze authority freezes and thaws")
    void plainMintsFreezeAndThaw() throws Exception {
        for (TokenStandard standard : new TokenStandard[]{TokenStandard.SPL_2022, TokenStandard.SPL}) {
            Registry registry = new Registry(standard);
            PublicKey program = standard == TokenStandard.SPL ? Token2022.CLASSIC_PROGRAM_ID : Token2022.PROGRAM_ID;
            PublicKey holder = new Account().getPublicKey();
            String tokens = Token2022.associatedTokenAddress(holder, registry.mint, program).toBase58();
            await(registry.admin.mintToHolder(registry.deploymentId, holder.toBase58(), BigInteger.valueOf(5)));

            assertThat(account(registry.mint).getValue().getOwner()).isEqualTo(program.toBase58());
            assertThat(registry.state(tokens).publicBalance()).isEqualTo(BigInteger.valueOf(5));
            assertThat(registry.state(tokens).frozen()).isFalse();
            await(registry.admin.freezeTokenAccount(registry.deploymentId, tokens));
            assertThat(registry.state(tokens).frozen()).isTrue();
            await(registry.admin.thawTokenAccount(registry.deploymentId, tokens, holder.toBase58()));
            assertThat(registry.state(tokens).frozen()).isFalse();
        }
    }

    // ── Harness ───────────────────────────────────────────────────────────

    /** A freshly deployed mint of one standard with the admin service wired to the validator. */
    private static final class Registry {

        private final UUID assetId = UUID.randomUUID();
        private final UUID deploymentId = UUID.randomUUID();
        private final PublicKey mint;
        private final SolanaTokenAdminService admin;

        private Registry(TokenStandard standard) throws Exception {
            UUID chainId = UUID.randomUUID();
            ChainConfig chain = new ChainConfig();
            chain.setId(chainId);
            chain.setIdentifier("SOLANA_DEVNET");
            chain.setChainType(ChainConfig.ChainType.SOLANA);
            chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
            chain.setEnabled(true);
            ChainConfigRepository chains = mock(ChainConfigRepository.class);
            when(chains.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.SOLANA)).thenReturn(List.of(chain));
            when(chains.findById(chainId)).thenReturn(Optional.of(chain));
            BlockchainClientRegistry clients = mock(BlockchainClientRegistry.class);
            when(clients.getSolanaClientByIdentifier(anyString())).thenReturn(client);
            WalletSigner wallets = mock(WalletSigner.class);
            when(wallets.solanaSignerForChain(any(), any()))
                    .thenReturn(new SoftwareEd25519Signer(REGISTRY.getSecretKey()));
            AssetLookupPort assets = mock(AssetLookupPort.class);
            when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(assetId,
                    "Validator Bond", "DE000A0000001", standard, "SOLANA", "TESTNET", null, null, "ISSUED")));
            SolanaProperties properties = new SolanaProperties();
            properties.setConfidentialTransferAuditorElgamalPubkey(AUDITOR_KEY);
            assertThat(HexFormat.of().parseHex(AUDITOR_KEY)).hasSize(32);
            ChainSubmissionExecutor direct = new ChainSubmissionExecutor() {
                @Override
                public <T> T execute(UUID chainConfigId, Supplier<T> submission) {
                    return submission.get();
                }
            };

            SolanaTokenService tokens = new SolanaTokenService(clients, wallets, chains, properties, direct, assets);
            var deployed = (standard == TokenStandard.SPL
                    ? tokens.createSplToken(assetId, Network.TESTNET, REGISTRY.getPublicKey().toBase58())
                    : tokens.createSplToken2022(assetId, Network.TESTNET, REGISTRY.getPublicKey().toBase58(),
                    SplExtensionSet.forStandard(standard))).get(2, TimeUnit.MINUTES);
            await(deployed.txHash());
            mint = new PublicKey(deployed.contractAddress());

            AssetDeployment deployment = new AssetDeployment();
            deployment.setId(deploymentId);
            deployment.setAssetId(assetId);
            deployment.setChainConfigId(chainId);
            deployment.setChain(Chain.SOLANA);
            deployment.setNetwork(Network.TESTNET);
            deployment.setContractAddress(mint.toBase58());
            deployment.setTokenDecimals(RegisterUnits.deployedDecimals(standard));
            AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
            when(deployments.findById(deploymentId)).thenReturn(Optional.of(deployment));
            admin = new SolanaTokenAdminService(deployments, clients, wallets, chains, direct, assets,
                    mock(HolderBlockGate.class), mock(TravelRuleGate.class));
        }

        private TokenAccountState state(String tokenAccount) {
            return admin.describeTokenAccount(deploymentId, tokenAccount);
        }
    }

    private static void send(TransactionInstruction... instructions) throws RpcException {
        Transaction transaction = new Transaction();
        Arrays.stream(instructions).forEach(transaction::addInstruction);
        String blockhash = client.getApi().getLatestBlockhash().getValue().getBlockhash();
        await(client.getApi().sendTransaction(transaction, List.of(REGISTRY), blockhash));
    }

    /** Waits until the cluster has finalised the transaction, the commitment preflight and reads default to. */
    private static void await(String signature) throws RpcException {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(1));
        String seen = "not seen by the cluster";
        while (Instant.now().isBefore(deadline)) {
            var status = client.getApi().getSignatureStatuses(List.of(signature), true).getValue().getFirst();
            if (status != null) {
                seen = status.getConfirmationStatus();
                if ("finalized".equals(seen)) {
                    return;
                }
            }
            pause();
        }
        throw new IllegalStateException("Transaction not finalised in time (" + seen + "): " + signature);
    }

    private static AccountInfo account(PublicKey address) throws RpcException {
        return client.getApi().getAccountInfo(address, Map.of("commitment", Commitment.CONFIRMED, "encoding", "base64"));
    }

    private static void pause() {
        LockSupport.parkNanos(Duration.ofMillis(250).toNanos());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
