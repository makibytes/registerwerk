package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ExplorerUrlBuilder;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.SorobanServer;
import org.stellar.sdk.requests.sorobanrpc.EventFilterType;
import org.stellar.sdk.requests.sorobanrpc.GetEventsRequest;
import org.stellar.sdk.responses.sorobanrpc.GetEventsResponse;
import org.stellar.sdk.responses.sorobanrpc.GetEventsResponse.EventInfo;
import org.stellar.sdk.responses.sorobanrpc.GetHealthResponse;
import org.stellar.sdk.scval.Scv;
import org.stellar.sdk.xdr.SCVal;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("StellarTransferSyncService — Soroban events from Stellar RPC")
class StellarTransferSyncServiceTest {

    private static final String CONTRACT = "CAC6W5WVRQQ22WKA2R6YCMH5DS25IEJF7HQSDOHOZC66NTPTTWUFMCMS";
    private static final long OLDEST = 1_000;
    private static final long LATEST = 5_000;

    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final IndexerStateRepository states = mock(IndexerStateRepository.class);
    private final TokenTransferRepository transfers = mock(TokenTransferRepository.class);
    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final IndexerDeploymentCursorRepository cursors = mock(IndexerDeploymentCursorRepository.class);
    private final SorobanServer server = mock(SorobanServer.class);
    private final StellarTransferSyncService service = new StellarTransferSyncService(chains, states, transfers,
            deployments, cursors, new IndexerSyncSupport(mock(PlatformTransactionManager.class), states),
            new ExplorerUrlBuilder(), url -> server);

    private final ChainConfig chain = new ChainConfig();
    private final AssetDeployment deployment = new AssetDeployment();
    private final String alice = KeyPair.random().getAccountId();
    private final String bob = KeyPair.random().getAccountId();

    @BeforeEach
    void setUp() throws IOException {
        chain.setId(UUID.randomUUID());
        chain.setIdentifier("STELLAR_TESTNET");
        chain.setRpcUrl("http://rpc");
        chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        deployment.setId(UUID.randomUUID());
        deployment.setAssetId(UUID.randomUUID());
        deployment.setContractAddress(CONTRACT);
        when(deployments.findByChainAndNetwork(Chain.STELLAR, Network.TESTNET)).thenReturn(List.of(deployment));
        when(server.getHealth()).thenReturn(new GetHealthResponse("healthy", LATEST, null, OLDEST, null, LATEST - OLDEST));
        when(states.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    private static String cursorAt(long ledger) {
        return (ledger << 32) + "-0000000001";
    }

    private EventInfo event(long ledger, int index, String txHash, List<SCVal> topics, SCVal value) {
        return new EventInfo(EventFilterType.CONTRACT, ledger, "2026-11-29T12:00:00Z", CONTRACT,
                (ledger << 32) + "-" + index, 0L, 1L, txHash,
                topics.stream().map(StellarTransferSyncServiceTest::base64).toList(), base64(value), true);
    }

    private static String base64(SCVal value) {
        try {
            return value.toXdrBase64();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SCVal amount(long units) {
        return Scv.toInt128(BigInteger.valueOf(units));
    }

    private static SCVal amountMap(long units) {
        LinkedHashMap<SCVal, SCVal> map = new LinkedHashMap<>();
        map.put(Scv.toSymbol("amount"), amount(units));
        return Scv.toMap(map);
    }

    private void givenPages(GetEventsResponse... pages) throws IOException {
        var stub = when(server.getEvents(any()));
        for (GetEventsResponse page : pages) {
            stub = stub.thenReturn(page);
        }
    }

    private static GetEventsResponse page(String cursor, EventInfo... events) {
        return new GetEventsResponse(List.of(events), cursor, LATEST, OLDEST, 0L, 0L);
    }

    private List<TokenTransfer> savedTransfers(int count) {
        ArgumentCaptor<TokenTransfer> saved = ArgumentCaptor.forClass(TokenTransfer.class);
        verify(transfers, times(count)).save(saved.capture());
        return saved.getAllValues();
    }

    @Test
    @DisplayName("mint, transfer and burn are booked with their ledger; other events are ignored")
    void booksTokenMovements() throws IOException {
        givenPages(page(cursorAt(LATEST),
                event(1_200, 1, "aa", List.of(Scv.toSymbol("mint"), Scv.toAddress(alice)), amountMap(100)),
                event(1_201, 1, "bb", List.of(Scv.toSymbol("transfer"), Scv.toAddress(alice),
                        Scv.toAddress(bob)), amount(40)),
                event(1_202, 1, "cc", List.of(Scv.toSymbol("address_frozen"), Scv.toAddress(bob)), amount(0)),
                event(1_203, 1, "dd", List.of(Scv.toSymbol("burn"), Scv.toAddress(bob)), amountMap(5))));

        service.syncChain(chain);

        assertThat(savedTransfers(3))
                .extracting(TokenTransfer::getEventType, TokenTransfer::getFromAddress, TokenTransfer::getToAddress,
                        TokenTransfer::getAmount, TokenTransfer::getBlockNumber, TokenTransfer::getFinalityStatus)
                .containsExactly(
                        tuple(TokenTransfer.EventType.MINT, null, alice, BigDecimal.valueOf(100), 1_200L,
                                FinalityLevel.FINALIZED),
                        tuple(TokenTransfer.EventType.TRANSFER, alice, bob, BigDecimal.valueOf(40), 1_201L,
                                FinalityLevel.FINALIZED),
                        tuple(TokenTransfer.EventType.BURN, bob, null, BigDecimal.valueOf(5), 1_203L,
                                FinalityLevel.FINALIZED));
    }

    @Test
    @DisplayName("a new deployment starts at the node's oldest ledger and follows cursors to the tip")
    void paginatesFromTheOldestLedger() throws IOException {
        givenPages(page(cursorAt(3_000)), page(cursorAt(LATEST),
                event(3_500, 1, "ee", List.of(Scv.toSymbol("mint"), Scv.toAddress(alice)), amount(1))));

        service.syncChain(chain);

        ArgumentCaptor<GetEventsRequest> requests = ArgumentCaptor.forClass(GetEventsRequest.class);
        verify(server, times(2)).getEvents(requests.capture());
        assertThat(requests.getAllValues().getFirst().getStartLedger()).isEqualTo(OLDEST);
        assertThat(requests.getAllValues().get(1).getStartLedger()).isNull();
        assertThat(requests.getAllValues().get(1).getPagination().getCursor()).isEqualTo(cursorAt(3_000));
        savedTransfers(1);
        ArgumentCaptor<IndexerDeploymentCursor> cursor = ArgumentCaptor.forClass(IndexerDeploymentCursor.class);
        verify(cursors).save(cursor.capture());
        assertThat(cursor.getValue().getCursorValue()).isEqualTo(cursorAt(LATEST));
    }

    @Test
    @DisplayName("a cursor older than the node's retention is a gap: nothing is booked and the chain records it")
    void refusesToSkipOverAGap() throws IOException {
        IndexerDeploymentCursor stale = new IndexerDeploymentCursor();
        stale.setCursorValue(cursorAt(OLDEST - 1));
        when(cursors.findByDeploymentIdAndIndexerType(deployment.getId(), IndexerState.IndexerType.STELLAR_RPC))
                .thenReturn(Optional.of(stale));

        service.syncChain(chain);

        verify(server, never()).getEvents(any());
        verify(transfers, never()).save(any());
        verify(cursors, never()).save(any());
        ArgumentCaptor<IndexerState> state = ArgumentCaptor.forClass(IndexerState.class);
        verify(states, org.mockito.Mockito.atLeastOnce()).save(state.capture());
        assertThat(state.getValue().getLastError()).contains("no longer holds the events");
    }

    @Test
    @DisplayName("events of one operation keep distinct, stable positions, and seen ones are not booked twice")
    void positionsAndDeduplication() throws IOException {
        assertThat(StellarTransferSyncService.logIndex(((7L << 32) + 3) + "-2"))
                .isNotEqualTo(StellarTransferSyncService.logIndex(((7L << 32) + 3) + "-1"));
        assertThat(StellarTransferSyncService.ledgerOf(cursorAt(77))).isEqualTo(77);
        givenPages(page(cursorAt(LATEST),
                event(1_200, 1, "aa", List.of(Scv.toSymbol("mint"), Scv.toAddress(alice)), amount(1))));
        when(transfers.existsByChainConfigIdAndTxHashAndLogIndexAndContractAddress(
                chain.getId(), "aa", 1, CONTRACT)).thenReturn(true);

        service.syncChain(chain);

        verify(transfers, never()).save(any());
    }
}
