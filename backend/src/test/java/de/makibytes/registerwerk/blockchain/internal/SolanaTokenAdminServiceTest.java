package de.makibytes.registerwerk.blockchain.internal;

import java.util.Map;
import org.p2p.solanaj.rpc.types.AccountInfo;
import org.p2p.solanaj.rpc.RpcException;
import org.p2p.solanaj.rpc.RpcClient;
import de.makibytes.registerwerk.shared.RegisterUnitsException;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.internal.SolanaTokenAdminService.TokenAccountState;
import de.makibytes.registerwerk.blockchain.internal.deploy.Token2022;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.finality.api.ChainQuarantinedException;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.internal.SoftwareEd25519Signer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.TransactionInstruction;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.charset.StandardCharsets;
import java.net.InetSocketAddress;
import java.net.InetAddress;
import com.sun.net.httpserver.HttpServer;
import java.nio.ByteOrder;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("SolanaTokenAdminService — registry controls and their guards")
class SolanaTokenAdminServiceTest {

    private static final String MINT = "So11111111111111111111111111111111111111112";

    private final UUID deploymentId = UUID.randomUUID();
    private final UUID assetId = UUID.randomUUID();
    private final UUID chainId = UUID.randomUUID();
    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final BlockchainClientRegistry clients = mock(BlockchainClientRegistry.class);
    private final WalletSigner wallets = mock(WalletSigner.class);
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final ChainSubmissionExecutor submissions = mock(ChainSubmissionExecutor.class);
    private final AssetLookupPort assets = mock(AssetLookupPort.class);
    private final HolderBlockGate blocks = mock(HolderBlockGate.class);
    private final TravelRuleGate travelRule = mock(TravelRuleGate.class);
    private final SolanaTokenAdminService service = new SolanaTokenAdminService(
            deployments, clients, wallets, chains, submissions, assets, blocks, travelRule);

    private void givenDeployment(TokenStandard standard, String assetStatus) {
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChainConfigId(chainId);
        deployment.setChain(Chain.SOLANA);
        deployment.setNetwork(Network.TESTNET);
        deployment.setContractAddress(MINT);
        deployment.setTokenDecimals(RegisterUnits.deployedDecimals(standard));
        when(deployments.findById(deploymentId)).thenReturn(Optional.of(deployment));
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(
                assetId, "Bond", null, standard, "SOLANA", "TESTNET", null, null, assetStatus)));
    }

    @Test
    void unknownDeploymentIsRefused() {
        when(deployments.findById(deploymentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.freezeTokenAccount(deploymentId, MINT))
                .isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void quarantineFailsBeforeClientLookupOrWalletSigning() {
        givenDeployment(TokenStandard.SPL_2022_BOND, "ISSUED");
        when(submissions.execute(eq(chainId), any())).thenThrow(new ChainQuarantinedException(chainId));

        assertThatThrownBy(() -> service.freezeTokenAccount(deploymentId, MINT))
                .isInstanceOf(ChainQuarantinedException.class);

        verify(clients, never()).getSolanaClientByIdentifier(any());
        verify(wallets, never()).solanaSignerForChain(any(), any());
        verify(chains, never()).findById(any());
    }

    @Test
    void correctionsAreRefusedWhileRegisterFrozen() {
        givenDeployment(TokenStandard.SPL_2022_BOND, "TRANSFER_PENDING");

        assertThatThrownBy(() -> service.permanentDelegateTransfer(deploymentId, MINT, MINT, MINT, BigInteger.ONE))
                .hasMessageContaining("frozen");
        assertThatThrownBy(() -> service.permanentDelegateBurn(deploymentId, MINT, BigInteger.ONE))
                .hasMessageContaining("frozen");
        verifyNoInteractions(submissions);
    }

    @Test
    @DisplayName("mints without a permanent delegate offer neither corrections nor pause")
    void plainMintsHaveNoCorrections() {
        for (TokenStandard plain : new TokenStandard[]{TokenStandard.SPL, TokenStandard.SPL_2022}) {
            givenDeployment(plain, "ISSUED");

            assertThatThrownBy(() -> service.permanentDelegateBurn(deploymentId, MINT, BigInteger.ONE))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("only freeze and thaw");
            assertThatThrownBy(() -> service.pause(deploymentId))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(submissions);
    }

    // ── Reading token accounts ────────────────────────────────────────────

    private static byte[] tokenAccount(PublicKey mint, PublicKey owner, long amount, int state) {
        ByteBuffer data = ByteBuffer.allocate(165).order(ByteOrder.LITTLE_ENDIAN);
        data.put(mint.toByteArray()).put(owner.toByteArray()).putLong(amount);
        data.put(108, (byte) state);
        return data.array();
    }

    @Test
    void parsesOwnerBalanceAndFrozenState() {
        PublicKey owner = new Account().getPublicKey();

        TokenAccountState state = SolanaTokenAdminService.parseTokenAccount(
                "acct", tokenAccount(new PublicKey(MINT), owner, -1L, 2), new PublicKey(MINT));

        assertThat(state.owner()).isEqualTo(owner.toBase58());
        assertThat(state.publicBalance()).isEqualTo(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE));
        assertThat(state.frozen()).isTrue();
    }

    @Test
    void refusesAccountsOfAnotherMintAndUninitialisedOnes() {
        PublicKey owner = new Account().getPublicKey();

        assertThatThrownBy(() -> SolanaTokenAdminService.parseTokenAccount(
                "acct", tokenAccount(new Account().getPublicKey(), owner, 1, 1), new PublicKey(MINT)))
                .hasMessageContaining("different mint");
        assertThatThrownBy(() -> SolanaTokenAdminService.parseTokenAccount(
                "acct", tokenAccount(new PublicKey(MINT), owner, 1, 0), new PublicKey(MINT)))
                .hasMessageContaining("not an initialised token account");
    }

    @Test
    @DisplayName("a correction thaws frozen accounts and freezes them again in the same transaction")
    void thawsAroundTheCorrection() {
        PublicKey registry = new Account().getPublicKey();
        TokenAccountState frozen = new TokenAccountState(new Account().getPublicKey().toBase58(), "a", BigInteger.TEN, true);
        TokenAccountState open = new TokenAccountState(new Account().getPublicKey().toBase58(), "b", BigInteger.ZERO, false);
        TransactionInstruction correction = Token2022.burnChecked(Token2022.PROGRAM_ID,
                new PublicKey(frozen.address()), new PublicKey(MINT), registry, BigInteger.ONE, 0);

        List<TransactionInstruction> instructions = SolanaTokenAdminService.whileThawed(Token2022.PROGRAM_ID,
                new PublicKey(MINT), registry, List.of(frozen, open), correction);

        assertThat(instructions.stream().map(i -> HexFormat.of().formatHex(i.getData(), 0, 1)))
                .containsExactly("0b", "0f", "0a"); // thaw, burn, freeze: the open account is left alone
        assertThat(instructions.getFirst().getKeys().getFirst().getPublicKey().toBase58()).isEqualTo(frozen.address());
    }

    // ── Issuance ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("issuance is refused before anything is signed")
    void issuanceGuards() {
        String wallet = new Account().getPublicKey().toBase58();

        givenDeployment(TokenStandard.SPL_2022_CONFIDENTIAL, "ISSUED");
        assertThatThrownBy(() -> service.mintToHolder(deploymentId, wallet, BigInteger.ONE))
                .hasMessageContaining("No units are issued on SPL_2022_CONFIDENTIAL");

        givenDeployment(TokenStandard.SPL_2022_BOND, "TRANSFER_PENDING");
        assertThatThrownBy(() -> service.mintToHolder(deploymentId, wallet, BigInteger.ONE))
                .hasMessageContaining("frozen");

        givenDeployment(TokenStandard.SPL_2022_BOND, "ISSUED");
        for (String notAWallet : new String[]{"0x" + "ab".repeat(20), "abc", ""}) {
            assertThatThrownBy(() -> service.mintToHolder(deploymentId, notAWallet, BigInteger.ONE))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a Solana wallet");
        }

        when(blocks.isBlocked(null, wallet)).thenReturn(true);
        assertThatThrownBy(() -> service.mintToHolder(deploymentId, wallet, BigInteger.ONE))
                .isInstanceOf(ComplianceGateException.class).hasMessageContaining("Sperrvermerk");
        verifyNoInteractions(submissions);
    }

    @Test
    @DisplayName("a deployment without whole units gets no issuance")
    void issuanceNeedsWholeUnits() {
        givenDeployment(TokenStandard.SPL_2022_BOND, "ISSUED");
        deployments.findById(deploymentId).orElseThrow().setTokenDecimals(null);

        assertThatThrownBy(() -> service.mintToHolder(deploymentId, new Account().getPublicKey().toBase58(),
                BigInteger.ONE)).isInstanceOf(RegisterUnitsException.class);
        verifyNoInteractions(submissions);
    }

    @Test
    @DisplayName("an account read goes through the real client: commitment confirmed, base64")
    void accountReadsWorkWithTheRealClient() throws Exception {
        givenDeployment(TokenStandard.SPL_2022_BOND, "ISSUED");
        givenCluster(Map.of());
        AtomicReference<String> sent = new AtomicReference<>();
        HttpServer rpc = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        rpc.createContext("/", exchange -> {
            sent.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] answer = "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"context\":{\"slot\":1},\"value\":null}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        rpc.start();
        try {
            // A mocked RpcApi accepts any parameter map; solanaj itself casts "commitment" to its enum.
            when(clients.getSolanaClientByIdentifier("SOLANA_DEVNET"))
                    .thenReturn(new RpcClient("http://127.0.0.1:" + rpc.getAddress().getPort()));
            String account = new Account().getPublicKey().toBase58();

            assertThatThrownBy(() -> service.describeTokenAccount(deploymentId, account))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no Solana account");
            assertThat(sent.get()).contains("getAccountInfo", "\"commitment\":\"confirmed\"",
                    "\"encoding\":\"base64\"");
        } finally {
            rpc.stop(0);
        }
    }

    /** A cluster that holds exactly the given accounts; the submission runs in place. */
    private RpcClient givenCluster(Map<String, AccountInfo> accounts) throws RpcException {
        ChainConfig chain = new ChainConfig();
        chain.setIdentifier("SOLANA_DEVNET");
        chain.setChainType(ChainConfig.ChainType.SOLANA);
        chain.setEnabled(true);
        when(chains.findById(chainId)).thenReturn(Optional.of(chain));
        when(submissions.execute(eq(chainId), any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
        RpcClient client = mock(RpcClient.class, RETURNS_DEEP_STUBS);
        when(clients.getSolanaClientByIdentifier("SOLANA_DEVNET")).thenReturn(client);
        when(wallets.solanaSignerForChain(any(), any()))
                .thenReturn(new SoftwareEd25519Signer(new Account().getSecretKey()));
        when(client.getApi().getAccountInfo(any(PublicKey.class), anyMap()))
                .thenAnswer(call -> accounts.get(call.<PublicKey>getArgument(0).toBase58()));
        return client;
    }

    private static AccountInfo accountOf(String program, byte[] data) {
        AccountInfo info = mock(AccountInfo.class, RETURNS_DEEP_STUBS);
        when(info.getValue().getOwner()).thenReturn(program);
        lenient().when(info.getDecodedData()).thenReturn(data);
        return info;
    }

    @Test
    @DisplayName("a mint does not lift a freeze")
    void issuanceRefusesAFrozenAccount() throws RpcException {
        givenDeployment(TokenStandard.SPL_2022_BOND, "ISSUED");
        PublicKey holder = new Account().getPublicKey();
        PublicKey held = Token2022.associatedTokenAddress(holder, new PublicKey(MINT), Token2022.PROGRAM_ID);
        RpcClient client = givenCluster(Map.of(held.toBase58(), accountOf(Token2022.PROGRAM_ID.toBase58(),
                tokenAccount(new PublicKey(MINT), holder, 5, 2))));

        assertThatThrownBy(() -> service.mintToHolder(deploymentId, holder.toBase58(), BigInteger.ONE))
                .isInstanceOf(ComplianceGateException.class).hasMessageContaining("is frozen");
        verify(client.getApi(), never()).sendRawTransaction(anyString(), any());
    }

    @Test
    @DisplayName("an address owned by a program is not a wallet")
    void issuanceRefusesProgramAccounts() throws RpcException {
        givenDeployment(TokenStandard.SPL_2022, "ISSUED");
        PublicKey tokenAccountAddress = new Account().getPublicKey();
        RpcClient client = givenCluster(Map.of(tokenAccountAddress.toBase58(),
                accountOf(Token2022.PROGRAM_ID.toBase58(), new byte[165])));

        assertThatThrownBy(() -> service.mintToHolder(deploymentId, tokenAccountAddress.toBase58(), BigInteger.ONE))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("is not a wallet");
        verify(client.getApi(), never()).sendRawTransaction(anyString(), any());
    }

    @Test
    @DisplayName("a new holder account is created and, on a frozen-by-default mint, admitted before the mint")
    void issuanceInstructionOrder() {
        PublicKey registry = new Account().getPublicKey();
        PublicKey holder = new Account().getPublicKey();
        PublicKey mint = new PublicKey(MINT);

        assertThat(opcodes(SolanaTokenAdminService.issuanceInstructions(
                Token2022.PROGRAM_ID, mint, registry, holder, false, true, BigInteger.TEN)))
                .containsExactly("01", "0b", "0e"); // create, thaw, mint
        assertThat(opcodes(SolanaTokenAdminService.issuanceInstructions(
                Token2022.PROGRAM_ID, mint, registry, holder, false, false, BigInteger.TEN)))
                .containsExactly("01", "0e");
        assertThat(opcodes(SolanaTokenAdminService.issuanceInstructions(
                Token2022.PROGRAM_ID, mint, registry, holder, true, true, BigInteger.TEN)))
                .containsExactly("0e");
    }

    private static List<String> opcodes(List<TransactionInstruction> instructions) {
        return instructions.stream().map(i -> HexFormat.of().formatHex(i.getData(), 0, 1)).toList();
    }
}
