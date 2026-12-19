package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.BlockchainTxProperties;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.RpcNode;
import de.makibytes.registerwerk.chain.api.RpcNodeRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.deployment.api.IndexedTransferLookup;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.response.EthBlock;
import org.web3j.protocol.core.methods.response.EthBlockNumber;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.utils.Numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The RPC fallback indexer feeds the register, so what matters is what it refuses to do: read past the finalized
 * block, call a history complete that is not, or touch a chain or token it cannot observe.
 */
@DisplayName("EvmRpcTransferSyncService")
class EvmRpcTransferSyncServiceTest {

    private static final String TOKEN = "0x00000000000000000000000000000000000000AA";
    private static final String HOLDER = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    private static final String ZERO = "0x0000000000000000000000000000000000000000";
    private static final String TOPIC = Hash.sha3String("Transfer(address,address,uint256)");

    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final IndexerStateRepository states = mock(IndexerStateRepository.class);
    private final IndexerDeploymentCursorRepository cursors = mock(IndexerDeploymentCursorRepository.class);
    private final TokenTransferRepository transfers = mock(TokenTransferRepository.class);
    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final IndexedTransferLookup indexed = mock(IndexedTransferLookup.class);
    private final BlockchainClientRegistry clients = mock(BlockchainClientRegistry.class);
    private final RpcNodeRepository rpcNodes = mock(RpcNodeRepository.class);
    private final AssetRepository assets = mock(AssetRepository.class);
    private final IndexerSyncSupport support = mock(IndexerSyncSupport.class);
    private final Web3j web3j = mock(Web3j.class);

    private final ChainConfig chain = new ChainConfig();
    private final AssetDeployment deployment = new AssetDeployment();
    private final IndexerState state = new IndexerState();
    private final List<long[]> queried = new ArrayList<>();
    private final List<Log> chainLogs = new ArrayList<>();

    private long head = 100;
    private BigInteger totalSupply = BigInteger.valueOf(6000);
    private IndexerDeploymentCursor cursor;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        chain.setId(UUID.randomUUID());
        chain.setIdentifier("ETHEREUM_SEPOLIA");
        ReflectionTestUtils.setField(chain, "chainType", ChainConfig.ChainType.EVM);
        ReflectionTestUtils.setField(chain, "finalityModel", ChainConfig.FinalityModel.DEPTH_BASED);

        deployment.setId(UUID.randomUUID());
        deployment.setAssetId(UUID.randomUUID());
        deployment.setChainConfigId(chain.getId());
        deployment.setContractAddress(TOKEN);
        deployment.setBlockNumber(5L);
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        givenStandard(TokenStandard.ERC20);

        when(deployments.findByChainConfigId(chain.getId())).thenReturn(List.of(deployment));
        when(clients.getEvmClientByIdentifier("ETHEREUM_SEPOLIA")).thenReturn(web3j);
        state.setChainConfigId(chain.getId());
        state.setIndexerType(IndexerState.IndexerType.EVM_RPC);
        state.setStatus(IndexerState.IndexerStatus.ACTIVE);
        when(states.findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.EVM_RPC))
                .thenReturn(Optional.of(state));
        when(cursors.findByDeploymentIdAndIndexerType(deployment.getId(), IndexerState.IndexerType.EVM_RPC))
                .thenAnswer(call -> Optional.ofNullable(cursor));
        when(cursors.save(any())).thenAnswer(call -> cursor = call.getArgument(0));
        // The register's view of the indexed supply: whatever was saved, mints minus burns.
        List<TokenTransfer> saved = new ArrayList<>();
        when(transfers.save(any())).thenAnswer(call -> {
            saved.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(indexed.finalizedBalance(deployment.getId(), ZERO)).thenAnswer(call -> saved.stream()
                .map(t -> ZERO.equals(t.getToAddress()) ? t.getAmount()
                        : ZERO.equals(t.getFromAddress()) ? t.getAmount().negate() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        doRunInTransaction();

        Request<?, EthBlockNumber> headRequest = mock(Request.class);
        when(headRequest.send()).thenAnswer(call -> {
            EthBlockNumber response = new EthBlockNumber();
            response.setResult(Numeric.encodeQuantity(BigInteger.valueOf(head)));
            return response;
        });
        when(web3j.ethBlockNumber()).thenAnswer(call -> headRequest);

        when(web3j.ethGetLogs(any(EthFilter.class))).thenAnswer(call -> {
            EthFilter filter = call.getArgument(0);
            long from = Numeric.decodeQuantity(filter.getFromBlock().getValue()).longValueExact();
            long to = Numeric.decodeQuantity(filter.getToBlock().getValue()).longValueExact();
            queried.add(new long[] {from, to});
            Request<?, EthLog> request = mock(Request.class);
            EthLog response = new EthLog();
            ReflectionTestUtils.setField(response, "result", chainLogs.stream()
                    .filter(log -> log.getBlockNumber().longValueExact() >= from
                            && log.getBlockNumber().longValueExact() <= to)
                    .map(EvmRpcTransferSyncServiceTest::asResult).toList());
            when(request.send()).thenReturn(response);
            return request;
        });

        when(web3j.ethGetBlockByNumber(any(DefaultBlockParameter.class), anyBoolean())).thenAnswer(call -> {
            DefaultBlockParameter at = call.getArgument(0);
            long number = Numeric.decodeQuantity(at.getValue()).longValueExact();
            Request<?, EthBlock> request = mock(Request.class);
            EthBlock response = new EthBlock();
            EthBlock.Block block = new EthBlock.Block();
            block.setNumber(Numeric.encodeQuantity(BigInteger.valueOf(number)));
            block.setTimestamp(Numeric.encodeQuantity(BigInteger.valueOf(1_700_000_000L + number)));
            response.setResult(block);
            when(request.send()).thenReturn(response);
            return request;
        });

        when(web3j.ethCall(any(), any())).thenAnswer(call -> {
            Request<?, EthCall> request = mock(Request.class);
            EthCall response = new EthCall();
            response.setResult(Numeric.toHexStringWithPrefixZeroPadded(totalSupply, 64));
            when(request.send()).thenReturn(response);
            return request;
        });
    }

    private void doRunInTransaction() {
        org.mockito.Mockito.doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(support).inTransaction(any());
    }

    private void givenStandard(TokenStandard standard) {
        Asset asset = new Asset();
        asset.setTokenStandard(standard);
        when(assets.findById(deployment.getAssetId())).thenReturn(Optional.of(asset));
    }

    private static EthLog.LogResult<Log> asResult(Log log) {
        EthLog.LogObject object = new EthLog.LogObject();
        ReflectionTestUtils.setField(object, "address", log.getAddress());
        object.setTopics(log.getTopics());
        object.setData(log.getData());
        object.setBlockNumber(Numeric.encodeQuantity(log.getBlockNumber()));
        object.setBlockHash(log.getBlockHash());
        object.setTransactionHash(log.getTransactionHash());
        object.setLogIndex(Numeric.encodeQuantity(log.getLogIndex()));
        @SuppressWarnings("unchecked")
        EthLog.LogResult<Log> result = (EthLog.LogResult<Log>) (EthLog.LogResult<?>) object;
        return result;
    }

    private static String topicOf(String address) {
        return "0x" + "0".repeat(24) + address.substring(2);
    }

    private void givenTransfer(long block, String from, String to, long amount) {
        Log log = new Log();
        log.setAddress(TOKEN.toLowerCase());
        log.setTopics(List.of(TOPIC, topicOf(from), topicOf(to)));
        log.setData(Numeric.toHexStringWithPrefixZeroPadded(BigInteger.valueOf(amount), 64));
        log.setBlockNumber(Numeric.encodeQuantity(BigInteger.valueOf(block)));
        log.setBlockHash("0x" + "AB".repeat(32));
        log.setTransactionHash("0x" + String.format("%064X", block));
        log.setLogIndex("0x1");
        chainLogs.add(log);
    }

    private EvmRpcTransferSyncService service(boolean enabled, int range, int rangesPerPass) {
        BlockchainTxProperties properties = new BlockchainTxProperties();
        properties.setDefaultConfirmations(64);
        properties.setConfirmationsByChain(new java.util.HashMap<>());
        return new EvmRpcTransferSyncService(chains, states, cursors, transfers, deployments, indexed, clients,
                properties, mock(de.makibytes.registerwerk.chain.api.ExplorerUrlBuilder.class), support,
                new EvmRpcIndexingPolicy(enabled, rpcNodes, assets), range, rangesPerPass);
    }

    private EvmRpcTransferSyncService service() {
        return service(true, 2000, 50);
    }

    @Test
    @DisplayName("a finalized mint is recorded as FINALIZED with the block's time, and the history is marked complete")
    void recordsAFinalizedMintAndMarksTheHistoryComplete() {
        givenTransfer(30, ZERO, HOLDER, 6000);

        service().syncChain(chain);

        ArgumentCaptor<TokenTransfer> saved = ArgumentCaptor.forClass(TokenTransfer.class);
        verify(transfers).save(saved.capture());
        TokenTransfer mint = saved.getValue();
        assertThat(mint.getEventType()).isEqualTo(TokenTransfer.EventType.MINT);
        assertThat(mint.getFinalityStatus()).isEqualTo(FinalityLevel.FINALIZED);
        assertThat(mint.getFromAddress()).isEqualTo(ZERO);
        assertThat(mint.getToAddress()).isEqualTo(HOLDER);
        assertThat(mint.getAmount()).isEqualByComparingTo("6000");
        assertThat(mint.getContractAddress()).isEqualTo(TOKEN.toLowerCase());
        assertThat(mint.getTxHash()).isEqualTo("0x" + String.format("%064x", 30));
        assertThat(mint.getBlockHash()).isEqualTo("0x" + "ab".repeat(32));
        assertThat(mint.getOccurredAt()).isEqualTo(Instant.ofEpochSecond(1_700_000_030L));
        assertThat(mint.getDeploymentId()).isEqualTo(deployment.getId());
        assertThat(mint.getAssetId()).isEqualTo(deployment.getAssetId());
        // head 100 with 64 confirmations: block 36 is the newest final one.
        assertThat(queried).singleElement().satisfies(range -> assertThat(range).containsExactly(5, 36));
        assertThat(cursor.getCursorValue()).isEqualTo("36");
        assertThat(cursor.getLastSyncedAt()).isNotNull();
        assertThat(state.getStatus()).isEqualTo(IndexerState.IndexerStatus.ACTIVE);
        assertThat(state.getLastSyncedBlock()).isEqualTo(36);
        assertThat(state.getLastSyncedBlockTime()).isEqualTo(Instant.ofEpochSecond(1_700_000_036L));
    }

    @Test
    @DisplayName("nothing newer than the finalized block is read, and a later pass resumes after the cursor")
    void neverReadsPastTheFinalizedBlockAndResumes() {
        totalSupply = BigInteger.ZERO;
        givenTransfer(40, ZERO, HOLDER, 6000);
        EvmRpcTransferSyncService service = service();

        service.syncChain(chain);
        verify(transfers, never()).save(any());

        head = 110;
        totalSupply = BigInteger.valueOf(6000);
        service.syncChain(chain);

        assertThat(queried).hasSize(2);
        assertThat(queried.get(1)).containsExactly(37, 46);
        verify(transfers).save(any());
    }

    @Test
    @DisplayName("a long history is read in ranges; until it is caught up it is not complete and gives no block time")
    void backfillsInRangesAndStaysIncompleteUntilCaughtUp() {
        EvmRpcTransferSyncService service = service(true, 10, 2);
        state.setLastSyncedBlockTime(Instant.now());

        service.syncChain(chain);

        assertThat(queried).hasSize(2);
        assertThat(queried.get(0)).containsExactly(5, 14);
        assertThat(queried.get(1)).containsExactly(15, 24);
        assertThat(cursor.getCursorValue()).isEqualTo("24");
        assertThat(cursor.getLastSyncedAt()).isNull();
        assertThat(state.getLastSyncedBlockTime()).isNull();
        verify(web3j, never()).ethCall(any(), any());
    }

    @Test
    @DisplayName("an on-chain total supply the indexed mints and burns do not add up to: the history is not complete")
    void aSupplyMismatchKeepsTheDeploymentUncovered() {
        givenTransfer(30, ZERO, HOLDER, 5000);

        service().syncChain(chain);

        assertThat(cursor.getLastSyncedAt()).isNull();
        assertThat(state.getLastError()).contains("total supply").contains("6000").contains("5000");
        assertThat(state.getLastSyncedBlockTime()).isNull();
    }

    @Test
    @DisplayName("a transfer already recorded is not recorded twice")
    void skipsRecordedTransfers() {
        givenTransfer(30, ZERO, HOLDER, 6000);
        when(transfers.existsByChainConfigIdAndTxHashAndLogIndexAndContractAddress(eq(chain.getId()),
                eq("0x" + String.format("%064x", 30)), eq(1), eq(TOKEN.toLowerCase()))).thenReturn(true);

        service().syncChain(chain);

        verify(transfers, never()).save(any());
    }

    @Test
    @DisplayName("a Transfer log of another shape (ERC-721) fails the pass instead of being guessed at")
    void anUnexpectedLogShapeFailsThePass() {
        givenTransfer(30, ZERO, HOLDER, 1);
        chainLogs.getFirst().setTopics(List.of(TOPIC, topicOf(ZERO), topicOf(HOLDER), "0x" + "0".repeat(63) + "1"));

        service().syncChain(chain);

        verify(support).recordFailure(eq(chain.getId()), eq("ETHEREUM_SEPOLIA"), eq(IndexerState.IndexerType.EVM_RPC),
                any(), eq(EvmRpcTransferSyncService.MAX_CONSECUTIVE_ERRORS));
        verify(transfers, never()).save(any());
    }

    @Test
    @DisplayName("a TAG_BASED chain whose node serves no finalized block records nothing and reports a failure")
    @SuppressWarnings("unchecked")
    void aTagBasedChainWithoutAFinalizedBlockRecordsNothing() throws Exception {
        ReflectionTestUtils.setField(chain, "finalityModel", ChainConfig.FinalityModel.TAG_BASED);
        Request<?, EthBlock> none = mock(Request.class);
        when(none.send()).thenReturn(new EthBlock());
        // doReturn: when(..) would run the setUp answer while stubbing.
        org.mockito.Mockito.doReturn(none).when(web3j)
                .ethGetBlockByNumber(eq(DefaultBlockParameterName.FINALIZED), anyBoolean());

        service().syncChain(chain);

        assertThat(queried).isEmpty();
        verify(support).recordFailure(any(), any(), eq(IndexerState.IndexerType.EVM_RPC), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("a deployment whose creation block is not final yet is neither read nor complete")
    void aDeploymentNewerThanTheFinalizedBlockWaits() {
        deployment.setBlockNumber(90L);

        service().syncChain(chain);

        assertThat(queried).isEmpty();
        verify(web3j, never()).ethCall(any(), any());
        assertThat(cursor == null ? null : cursor.getLastSyncedAt()).isNull();
    }

    @Test
    @DisplayName("disabled: no chain is looked at")
    void disabledDoesNothing() {
        service(false, 2000, 50).syncAllChains();

        verifyNoInteractions(chains, web3j);
    }

    @Test
    @DisplayName("chains indexed by a Graph Node or by Chaincache are left to them")
    void leavesChainsWithAnotherIndexerAlone() {
        EvmRpcIndexingPolicy policy = new EvmRpcIndexingPolicy(true, rpcNodes, assets);
        assertThat(policy.indexes(chain)).isTrue();

        chain.setGraphNodeUrl("http://graph");
        assertThat(policy.indexes(chain)).isFalse();
        chain.setGraphNodeUrl(null);

        when(rpcNodes.findByChainConfig_IdAndKindAndEnabledTrue(chain.getId(), RpcNode.NodeKind.CHAINCACHE))
                .thenReturn(List.of(new RpcNode()));
        assertThat(policy.indexes(chain)).isFalse();
    }

    @Test
    @DisplayName("only confirmed ERC-20 and ERC-3643 deployments with a known creation block can be shown complete")
    void eligibility() {
        EvmRpcIndexingPolicy policy = new EvmRpcIndexingPolicy(true, rpcNodes, assets);
        assertThat(policy.gap(deployment)).isEmpty();
        givenStandard(TokenStandard.ERC3643);
        assertThat(policy.gap(deployment)).isEmpty();

        for (TokenStandard other : List.of(TokenStandard.ERC721, TokenStandard.ERC1155, TokenStandard.ERC3525,
                TokenStandard.ERC4626, TokenStandard.CONF_ERC20)) {
            givenStandard(other);
            assertThat(policy.gap(deployment)).get().asString().contains(other.name());
        }
        givenStandard(TokenStandard.ERC20);

        // The demo's seeded deployments: no creation block, and synthetic transfer rows that must not be added to.
        deployment.setBlockNumber(null);
        assertThat(policy.gap(deployment)).get().asString().contains("creation block");
        deployment.setBlockNumber(5L);

        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.PENDING);
        assertThat(policy.gap(deployment)).get().asString().contains("PENDING");
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);

        deployment.setContractAddress("0x-PENDING-1");
        assertThat(policy.gap(deployment)).get().asString().contains("contract address");
    }
}
