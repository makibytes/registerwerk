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
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.stellar.sdk.SorobanServer;
import org.stellar.sdk.requests.sorobanrpc.EventFilterType;
import org.stellar.sdk.requests.sorobanrpc.GetEventsRequest;
import org.stellar.sdk.responses.sorobanrpc.GetEventsResponse;
import org.stellar.sdk.responses.sorobanrpc.GetEventsResponse.EventInfo;
import org.stellar.sdk.scval.Scv;
import org.stellar.sdk.xdr.SCVal;
import org.stellar.sdk.xdr.SCValType;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Books the SEP-41 events of deployed Soroban tokens ({@code transfer}, {@code mint}, {@code burn}) from
 * Stellar RPC {@code getEvents} into {@code token_transfer}. Forced transfers and recoveries emit
 * {@code transfer}, so they are booked like any other movement. Closed ledgers are final.
 *
 * <p>Each deployment keeps its own cursor. Stellar RPC keeps events only for a limited retention window
 * (days): a cursor that fell out of it is a gap the indexer cannot close, so it records an error instead of
 * continuing past it. A new deployment starts at the oldest ledger the node still has.
 */
@Service
public class StellarTransferSyncService {

    private static final Logger log = LoggerFactory.getLogger(StellarTransferSyncService.class);

    static final int MAX_CONSECUTIVE_ERRORS = 10;
    static final long PAGE_LIMIT = 100;
    /** Bounds one pass; the next pass continues from the saved cursor. */
    private static final int MAX_PAGES_PER_PASS = 50;

    private final ChainConfigRepository chainConfigRepository;
    private final IndexerStateRepository indexerStateRepository;
    private final TokenTransferRepository tokenTransferRepository;
    private final AssetDeploymentRepository assetDeploymentRepository;
    private final IndexerDeploymentCursorRepository cursorRepository;
    private final IndexerSyncSupport syncSupport;
    private final ExplorerUrlBuilder explorerUrlBuilder;
    private final Function<String, SorobanServer> servers;

    @Autowired
    public StellarTransferSyncService(
            ChainConfigRepository chainConfigRepository,
            IndexerStateRepository indexerStateRepository,
            TokenTransferRepository tokenTransferRepository,
            AssetDeploymentRepository assetDeploymentRepository,
            IndexerDeploymentCursorRepository cursorRepository,
            IndexerSyncSupport syncSupport,
            ExplorerUrlBuilder explorerUrlBuilder) {
        this(chainConfigRepository, indexerStateRepository, tokenTransferRepository, assetDeploymentRepository,
                cursorRepository, syncSupport, explorerUrlBuilder, cachedServers());
    }

    StellarTransferSyncService(
            ChainConfigRepository chainConfigRepository,
            IndexerStateRepository indexerStateRepository,
            TokenTransferRepository tokenTransferRepository,
            AssetDeploymentRepository assetDeploymentRepository,
            IndexerDeploymentCursorRepository cursorRepository,
            IndexerSyncSupport syncSupport,
            ExplorerUrlBuilder explorerUrlBuilder,
            Function<String, SorobanServer> servers) {
        this.chainConfigRepository = chainConfigRepository;
        this.indexerStateRepository = indexerStateRepository;
        this.tokenTransferRepository = tokenTransferRepository;
        this.assetDeploymentRepository = assetDeploymentRepository;
        this.cursorRepository = cursorRepository;
        this.syncSupport = syncSupport;
        this.explorerUrlBuilder = explorerUrlBuilder;
        this.servers = servers;
    }

    private static Function<String, SorobanServer> cachedServers() {
        Map<String, SorobanServer> cache = new ConcurrentHashMap<>();
        return url -> cache.computeIfAbsent(url, SorobanServer::new);
    }

    @SchedulerLock(name = "stellarTransferSync", lockAtMostFor = "PT1M", lockAtLeastFor = "PT20S")
    @Scheduled(fixedDelay = 30_000, initialDelay = 75_000)
    public void syncAllStellarChains() {
        for (ChainConfig chain : chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STELLAR)) {
            try {
                syncChain(chain);
            } catch (Exception e) {
                log.error("Unexpected error syncing Stellar chain {}: {}", chain.getIdentifier(), e.getMessage(), e);
            }
        }
    }

    /**
     * One pass over the chain's token contracts. Every deployment is persisted in its own transaction with its
     * cursor, so a failing one keeps its cursor and does not roll back the others; any failure is counted in
     * the chain's {@code STELLAR_RPC} state.
     */
    public void syncChain(ChainConfig chain) {
        Network network = Network.valueOf(chain.getNetworkType().name());
        List<AssetDeployment> deployments = assetDeploymentRepository.findByChainAndNetwork(Chain.STELLAR, network)
                .stream()
                .filter(d -> d.getContractAddress() != null && d.getContractAddress().startsWith("C"))
                .filter(d -> d.getDeploymentStatus() != AssetDeployment.DeploymentStatus.FAILED)
                .toList();
        if (deployments.isEmpty()) {
            return;
        }
        IndexerState state = indexerStateRepository
                .findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.STELLAR_RPC)
                .orElse(null);
        if (state != null && state.getStatus() == IndexerState.IndexerStatus.ERROR
                && state.getConsecutiveErrors() >= MAX_CONSECUTIVE_ERRORS) {
            log.warn("Skipping Stellar chain {} - indexer is in ERROR state with {} consecutive errors.",
                    chain.getIdentifier(), state.getConsecutiveErrors());
            return;
        }

        SorobanServer server = servers.apply(chain.getRpcUrl());
        Exception firstFailure = null;
        int saved = 0;
        for (AssetDeployment deployment : deployments) {
            try {
                saved += syncDeployment(chain, server, deployment);
            } catch (Exception e) {
                log.warn("Stellar chain {}: deployment {} not synced this pass: {}", chain.getIdentifier(),
                        deployment.getId(), e.getMessage());
                if (firstFailure == null) {
                    firstFailure = e;
                }
            }
        }
        if (firstFailure != null) {
            syncSupport.recordFailure(chain.getId(), chain.getIdentifier(),
                    IndexerState.IndexerType.STELLAR_RPC, firstFailure, MAX_CONSECUTIVE_ERRORS);
            return;
        }
        syncSupport.inTransaction(() -> {
            IndexerState s = loadOrCreateState(chain);
            s.setLastSyncedAt(Instant.now());
            s.setConsecutiveErrors(0);
            s.setLastError(null);
            s.setStatus(IndexerState.IndexerStatus.ACTIVE);
            indexerStateRepository.save(s);
        });
        if (saved > 0) {
            log.info("Stellar chain {}: synced {} new transfer(s).", chain.getIdentifier(), saved);
        }
    }

    private int syncDeployment(ChainConfig chain, SorobanServer server, AssetDeployment deployment)
            throws IOException {
        String cursor = cursorRepository
                .findByDeploymentIdAndIndexerType(deployment.getId(), IndexerState.IndexerType.STELLAR_RPC)
                .map(IndexerDeploymentCursor::getCursorValue)
                .filter(c -> !c.isBlank())
                .orElse(null);
        List<EventInfo> events = new ArrayList<>();
        var health = server.getHealth();
        if (cursor != null && ledgerOf(cursor) < health.getOldestLedger()) {
            throw new IllegalStateException("Stellar RPC no longer holds the events after ledger " + ledgerOf(cursor)
                    + " (its oldest ledger is " + health.getOldestLedger() + "). Transfers of deployment "
                    + deployment.getId() + " may be missing: reconcile them from an archive before resetting the cursor.");
        }
        long latestLedger = health.getLatestLedger();
        for (int page = 0; page < MAX_PAGES_PER_PASS; page++) {
            GetEventsResponse response = server.getEvents(request(deployment.getContractAddress(), cursor,
                    health.getOldestLedger()));
            events.addAll(response.getEvents());
            String next = response.getCursor();
            if (next == null || next.equals(cursor)) {
                break;
            }
            cursor = next;
            // The node scans a limited ledger range per request: continue until the cursor reaches the tip.
            if (response.getEvents().size() < PAGE_LIMIT && ledgerOf(next) >= latestLedger) {
                break;
            }
        }
        return persist(chain, deployment, events, cursor);
    }

    private static GetEventsRequest request(String contractId, String cursor, long startLedger) {
        var request = GetEventsRequest.builder().filter(GetEventsRequest.EventFilter.builder()
                .type(EventFilterType.CONTRACT).contractIds(List.of(contractId)).build());
        var pagination = GetEventsRequest.PaginationOptions.builder().limit(PAGE_LIMIT);
        if (cursor == null) {
            request.startLedger(startLedger);
        } else {
            pagination.cursor(cursor);
        }
        return request.pagination(pagination.build()).build();
    }

    /** An event cursor is {@code <total-order-id>-<index>}; the id's upper 32 bits are the ledger. */
    static long ledgerOf(String cursor) {
        int dash = cursor.indexOf('-');
        return Long.parseUnsignedLong(dash < 0 ? cursor : cursor.substring(0, dash)) >>> 32;
    }

    private int persist(ChainConfig chain, AssetDeployment deployment, List<EventInfo> events, String cursor) {
        AtomicInteger saved = new AtomicInteger();
        syncSupport.inTransaction(() -> {
            for (EventInfo event : events) {
                TokenTransfer transfer = toTransfer(chain, deployment, event);
                if (transfer == null || tokenTransferRepository.existsByChainConfigIdAndTxHashAndLogIndexAndContractAddress(
                        chain.getId(), transfer.getTxHash(), transfer.getLogIndex(), transfer.getContractAddress())) {
                    continue;
                }
                tokenTransferRepository.save(transfer);
                saved.incrementAndGet();
            }
            if (cursor == null) {
                return;
            }
            IndexerDeploymentCursor position = cursorRepository
                    .findByDeploymentIdAndIndexerType(deployment.getId(), IndexerState.IndexerType.STELLAR_RPC)
                    .orElseGet(() -> {
                        IndexerDeploymentCursor c = new IndexerDeploymentCursor();
                        c.setDeploymentId(deployment.getId());
                        c.setIndexerType(IndexerState.IndexerType.STELLAR_RPC);
                        return c;
                    });
            position.setCursorValue(cursor);
            position.setLastSyncedAt(Instant.now());
            cursorRepository.save(position);
        });
        return saved.get();
    }

    /** {@code null} for events that move no units (freezes, approvals, allowlist and role changes). */
    private TokenTransfer toTransfer(ChainConfig chain, AssetDeployment deployment, EventInfo event) {
        if (Boolean.FALSE.equals(event.getInSuccessfulContractCall()) || event.getTopic().size() < 2) {
            return null;
        }
        try {
            SCVal name = SCVal.fromXdrBase64(event.getTopic().get(0));
            if (name.getDiscriminant() != SCValType.SCV_SYMBOL) {
                return null;
            }
            TokenTransfer.EventType type;
            String from = null;
            String to = null;
            switch (Scv.fromSymbol(name)) {
                case "transfer" -> {
                    type = TokenTransfer.EventType.TRANSFER;
                    from = address(event.getTopic().get(1));
                    to = address(event.getTopic().get(2));
                }
                case "mint" -> {
                    type = TokenTransfer.EventType.MINT;
                    to = address(event.getTopic().get(1));
                }
                case "burn" -> {
                    type = TokenTransfer.EventType.BURN;
                    from = address(event.getTopic().get(1));
                }
                default -> {
                    return null;
                }
            }
            TokenTransfer transfer = new TokenTransfer();
            transfer.setChainConfigId(chain.getId());
            transfer.setContractAddress(deployment.getContractAddress());
            transfer.setDeploymentId(deployment.getId());
            transfer.setAssetId(deployment.getAssetId());
            transfer.setEventType(type);
            transfer.setFromAddress(from);
            transfer.setToAddress(to);
            transfer.setAmount(new BigDecimal(amount(SCVal.fromXdrBase64(event.getValue()))));
            transfer.setTxHash(event.getTransactionHash());
            transfer.setBlockNumber(event.getLedger());
            transfer.setLogIndex(logIndex(event.getId()));
            transfer.setOccurredAt(IndexerTimestamps.clampFuture(Instant.parse(event.getLedgerClosedAt()),
                    chain.getIdentifier()));
            transfer.setExplorerTxUrl(explorerUrlBuilder.buildTxUrl(chain, event.getTransactionHash()));
            transfer.setRawData(Map.of("eventId", event.getId()));
            transfer.setFinalityStatus(FinalityLevel.FINALIZED);
            return transfer;
        } catch (IOException | IllegalArgumentException e) {
            // A token event that cannot be decoded must not be skipped silently: it may move units.
            throw new IllegalStateException("Cannot decode Stellar event " + event.getId() + ": " + e.getMessage(), e);
        }
    }

    private static String address(String topic) throws IOException {
        return Scv.fromAddress(SCVal.fromXdrBase64(topic)).toString();
    }

    /** SEP-41 data is the bare amount, or a map carrying {@code amount} (mint, burn, muxed transfers). */
    private static BigInteger amount(SCVal value) {
        if (value.getDiscriminant() == SCValType.SCV_MAP) {
            SCVal amount = Scv.fromMap(value).get(Scv.toSymbol("amount"));
            if (amount == null) {
                throw new IllegalArgumentException("event data has no amount");
            }
            return Scv.fromInt128(amount);
        }
        return Scv.fromInt128(value);
    }

    /**
     * A per-transaction position that is stable across reads: the operation index (low 12 bits of the total
     * order id) and the event's index within it.
     */
    static int logIndex(String eventId) {
        int dash = eventId.indexOf('-');
        long toid = Long.parseUnsignedLong(eventId.substring(0, dash));
        int index = Integer.parseInt(eventId.substring(dash + 1));
        return Math.toIntExact((toid & 0xFFF) * 100_000 + index);
    }

    private IndexerState loadOrCreateState(ChainConfig chain) {
        return indexerStateRepository
                .findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.STELLAR_RPC)
                .orElseGet(() -> {
                    IndexerState s = new IndexerState();
                    s.setChainConfigId(chain.getId());
                    s.setIndexerType(IndexerState.IndexerType.STELLAR_RPC);
                    s.setStatus(IndexerState.IndexerStatus.ACTIVE);
                    return indexerStateRepository.save(s);
                });
    }
}
