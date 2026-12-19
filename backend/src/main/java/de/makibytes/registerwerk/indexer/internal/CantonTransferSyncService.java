package de.makibytes.registerwerk.indexer.internal;

import com.daml.ledger.javaapi.data.*;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.CantonInstrument;
import de.makibytes.registerwerk.blockchain.api.CantonRegistryModel;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Indexes the registry's Canton instruments from the Ledger API update stream.
 *
 * <p>Keeps one {@code UpdateService.GetUpdates} stream open per enabled Canton chain, resuming from the
 * offset in {@code indexer_state.last_synced_signature}. It follows the CIP-0056 holding interface and
 * books only the registry's own holdings ({@link #registryHolding}). An archive carries only the consumed
 * contract id, so {@link CantonHoldingSnapshot} durably mirrors the open holdings.
 *
 * <p>Movements are the net change per (instrument, owner) of each update ({@link CantonHoldingMovements}): a
 * transfer's split books the moved part (the change stays with the sender), locking and freezing book
 * nothing, issuance and cancellation are MINT and BURN. An instrument no confirmed deployment on the chain
 * has as its contract address is not booked (counted in
 * {@code registerwerk.indexer.canton.untracked_instrument}); its snapshots are still kept.
 *
 * <p>The stream writes state only when the ledger is busy, so a heartbeat re-stamps {@code last_synced_at}
 * while the subscription is alive. A broken stream drops its subscription, so the coverage goes stale.
 */
@Service
public class CantonTransferSyncService {

    private static final Logger log = LoggerFactory.getLogger(CantonTransferSyncService.class);

    static final int MAX_CONSECUTIVE_ERRORS = 5;

    /** Ledger API v2 offsets are monotonically increasing int64 values; zero starts at genesis. */
    private static final long LEDGER_BEGIN = 0L;

    private final BlockchainClientRegistry registry;
    private final ChainConfigRepository chainConfigRepository;
    private final IndexerStateRepository indexerStateRepository;
    private final TokenTransferRepository tokenTransferRepository;
    private final CantonHoldingSnapshotRepository holdingSnapshotRepository;
    private final AssetDeploymentRepository assetDeploymentRepository;
    private final IndexerSyncSupport syncSupport;
    private final MeterRegistry meterRegistry;

    private static final Duration SETTLED_AFTER = Duration.ofMinutes(1);

    /** A live subscription of one chain. */
    private record Stream(CantonLedgerClient client, CantonLedgerClient.Subscription subscription, Instant since) {}

    /** chainConfigId -> live stream. */
    private final Map<UUID, Stream> activeSubscriptions = new ConcurrentHashMap<>();

    public CantonTransferSyncService(
            BlockchainClientRegistry registry,
            ChainConfigRepository chainConfigRepository,
            IndexerStateRepository indexerStateRepository,
            TokenTransferRepository tokenTransferRepository,
            CantonHoldingSnapshotRepository holdingSnapshotRepository,
            AssetDeploymentRepository assetDeploymentRepository,
            IndexerSyncSupport syncSupport,
            MeterRegistry meterRegistry) {
        this.registry                  = registry;
        this.chainConfigRepository     = chainConfigRepository;
        this.indexerStateRepository    = indexerStateRepository;
        this.tokenTransferRepository   = tokenTransferRepository;
        this.holdingSnapshotRepository = holdingSnapshotRepository;
        this.assetDeploymentRepository = assetDeploymentRepository;
        this.syncSupport               = syncSupport;
        this.meterRegistry             = meterRegistry;
    }

    // ── Subscriptions ─────────────────────────────────────────────────────────

    /**
     * Subscribes every enabled Canton chain that has no live stream: at start, for chains enabled later, and
     * after a broken stream. Chains in ERROR are retried too, since the monitor puts a chain that has never
     * synced into ERROR; {@link #heartbeat()} returns a healthy one to ACTIVE.
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 15_000)
    public synchronized void subscribeEnabledChains() {
        List<ChainConfig> enabled = chainConfigRepository.findByEnabledTrue().stream()
                .filter(c -> c.getChainType() == ChainConfig.ChainType.CANTON)
                .filter(c -> c.getRpcUrl() != null && !c.getRpcUrl().isBlank())
                .toList();
        // A disabled chain is no longer followed.
        Set<UUID> enabledIds = enabled.stream().map(ChainConfig::getId).collect(Collectors.toSet());
        activeSubscriptions.keySet().stream().filter(id -> !enabledIds.contains(id)).toList()
                .forEach(this::unsubscribe);
        for (ChainConfig chain : enabled) {
            if (activeSubscriptions.containsKey(chain.getId())) {
                continue;
            }
            try {
                subscribeToChain(chain);
            } catch (Exception e) {
                log.error("Failed to start Canton stream for chain {}: {}", chain.getIdentifier(), e.getMessage(), e);
                syncSupport.recordFailure(chain.getId(), chain.getIdentifier(),
                        IndexerState.IndexerType.CANTON_STREAM, e, MAX_CONSECUTIVE_ERRORS);
            }
        }
    }

    private void unsubscribe(UUID chainId) {
        Stream stream = activeSubscriptions.remove(chainId);
        if (stream != null) {
            stream.subscription().close();
        }
    }

    @PreDestroy
    public void stopSubscriptions() {
        activeSubscriptions.values().forEach(stream -> stream.subscription().close());
        activeSubscriptions.clear();
        log.info("Canton indexer subscriptions stopped.");
    }

    /**
     * Liveness evidence for the coverage guard: a stream that has stayed up for a minute, on a participant
     * that answers, is following the ledger, even when it is quiet and no update arrives.
     */
    @SchedulerLock(name = "cantonStreamHeartbeat", lockAtMostFor = "PT4M")
    @Scheduled(fixedDelay = 300_000, initialDelay = 120_000)
    public void heartbeat() {
        Instant settled = Instant.now().minus(SETTLED_AFTER);
        for (Map.Entry<UUID, Stream> entry : activeSubscriptions.entrySet()) {
            Stream stream = entry.getValue();
            if (stream.since().isAfter(settled)) {
                continue;
            }
            try {
                stream.client().getLedgerEnd();
                syncSupport.inTransaction(() -> indexerStateRepository
                        .findByChainConfigIdAndIndexerType(entry.getKey(), IndexerState.IndexerType.CANTON_STREAM)
                        .ifPresent(state -> {
                            state.setLastSyncedAt(Instant.now());
                            state.setStatus(IndexerState.IndexerStatus.ACTIVE);
                            state.setConsecutiveErrors(0);
                            state.setLastError(null);
                            indexerStateRepository.save(state);
                        }));
            } catch (Exception e) {
                log.warn("Canton heartbeat failed for chain {}: {}", entry.getKey(), e.getMessage());
            }
        }
    }

    // ── Per-chain subscription ────────────────────────────────────────────────

    private void subscribeToChain(ChainConfig chain) {
        CantonLedgerClient client = registry.getCantonClientByIdentifier(chain.getIdentifier());

        IndexerState state = getOrCreateIndexerState(chain);
        long beginOffset = resolveBeginOffset(state);
        CantonLedgerClient.Subscription sub = client.subscribeInterface(
                CantonRegistryModel.HOLDING_INTERFACE, beginOffset,
                tx -> handleTransaction(chain, tx),
                err -> handleStreamError(chain, err));

        activeSubscriptions.put(chain.getId(), new Stream(client, sub, Instant.now()));
        log.info("Canton stream subscription started for chain {}", chain.getIdentifier());
    }

    // ── Transaction processing ────────────────────────────────────────────────

    /**
     * Applies one update atomically (rows, snapshots and offset in one transaction). A failure
     * rolls everything back and propagates so the gRPC stream errors out and reconnects from the
     * last committed offset instead of silently skipping the update.
     */
    void handleTransaction(ChainConfig chain, Transaction tx) {
        List<CantonHoldingMovements.Holding> creates = new ArrayList<>();
        List<String> archivedContractIds = new ArrayList<>();

        for (Event event : tx.getEvents()) {
            if (event instanceof CreatedEvent created) {
                registryHolding(created).ifPresent(creates::add);
            } else if (event instanceof ArchivedEvent archived
                    && isRegistryHoldingTemplate(archived.getPackageName(), archived.getTemplateId())) {
                archivedContractIds.add(archived.getContractId());
            }
        }
        Instant occurredAt = resolveOccurredAt(tx);

        syncSupport.inTransaction(() -> {
            Map<String, AssetDeployment> deployments = deploymentsByInstrument(chain);
            CantonHoldingMovements.Plan plan = CantonHoldingMovements.plan(creates, archivedContractIds,
                    id -> holdingSnapshotRepository.findById(id).map(snap -> new CantonHoldingMovements.Holding(
                            snap.getContractId(), snap.getOwner(), snap.getInstrument(), snap.getAmount())));

            for (String contractId : plan.unresolved()) {
                log.warn("Canton Holding archived with no known snapshot (created before this indexer started) "
                        + "chain={} contractId={} - balance effect unknown, nothing booked.",
                        chain.getIdentifier(), contractId);
                meterRegistry.counter("registerwerk.indexer.canton.unresolved_archive").increment();
            }
            for (CantonHoldingMovements.Movement m : plan.movements()) {
                AssetDeployment deployment = deployments.get(m.instrument());
                if (deployment == null) {
                    log.warn("Canton instrument {} on chain {} maps to no CONFIRMED deployment; movement not booked.",
                            m.instrument(), chain.getIdentifier());
                    meterRegistry.counter("registerwerk.indexer.canton.untracked_instrument").increment();
                    continue;
                }
                recordTransfer(chain, deployment, tx, occurredAt, m);
            }
            plan.consumed().forEach(holdingSnapshotRepository::deleteById);
            for (CantonHoldingMovements.Holding h : plan.survivors()) {
                holdingSnapshotRepository.save(new CantonHoldingSnapshot(
                        h.contractId(), chain.getId(), h.instrument(), h.owner(), h.amount()));
            }

            IndexerState state = getOrCreateIndexerState(chain);
            state.setLastSyncedSignature(Long.toString(tx.getOffset()));
            state.setLastSyncedAt(Instant.now());
            state.setConsecutiveErrors(0);
            state.setLastError(null);
            state.setStatus(IndexerState.IndexerStatus.ACTIVE);
            indexerStateRepository.save(state);
        });
    }

    private Map<String, AssetDeployment> deploymentsByInstrument(ChainConfig chain) {
        Map<String, AssetDeployment> byInstrument = new HashMap<>();
        for (AssetDeployment d : assetDeploymentRepository.findByChainConfigId(chain.getId())) {
            if (d.getDeploymentStatus() == AssetDeployment.DeploymentStatus.CONFIRMED
                    && d.getContractAddress() != null && !d.getContractAddress().isBlank()) {
                byInstrument.putIfAbsent(d.getContractAddress(), d);
            }
        }
        return byInstrument;
    }

    private void recordTransfer(ChainConfig chain, AssetDeployment deployment, Transaction tx, Instant occurredAt,
                                CantonHoldingMovements.Movement m) {
        String txHash = tx.getUpdateId();
        if (tokenTransferRepository.existsByChainConfigIdAndTxHashAndLogIndexAndContractAddress(
                chain.getId(), txHash, m.index(), m.instrument())) {
            return; // replay of an already booked update
        }
        TokenTransfer tt = new TokenTransfer();
        tt.setChainConfigId(chain.getId());
        tt.setDeploymentId(deployment.getId());
        tt.setAssetId(deployment.getAssetId());
        tt.setContractAddress(m.instrument());
        tt.setFromAddress(m.from());
        tt.setToAddress(m.to());
        tt.setAmount(m.amount());
        tt.setEventType(m.type());
        tt.setOccurredAt(occurredAt);
        tt.setTxHash(txHash);
        tt.setLogIndex(m.index());
        // A Canton synchronizer commits transactions atomically - once a participant observes an update on
        // the Ledger API stream, that commit is final; there is no probabilistic-finality/reorg model.
        tt.setFinalityStatus(FinalityLevel.FINALIZED);
        tokenTransferRepository.save(tt);
        log.debug("Canton transfer recorded: chain={} type={} instrument={} from={} to={} amount={}",
                chain.getIdentifier(), m.type(), m.instrument(), m.from(), m.to(), m.amount());
    }

    /** Daml's {@code Transaction} carries the ledger's effective time for the commit. */
    private Instant resolveOccurredAt(Transaction tx) {
        try {
            return tx.getEffectiveAt();
        } catch (Exception e) {
            log.warn("Canton transaction {} has no effective-time available; falling back to processing time",
                    tx.getUpdateId());
            return Instant.now();
        }
    }

    // ── Error handling ────────────────────────────────────────────────────────

    private void handleStreamError(ChainConfig chain, Throwable err) {
        log.error("Canton stream error for chain {}: {}", chain.getIdentifier(), err.getMessage(), err);
        // The next run of subscribeEnabledChains reconnects from the last committed offset.
        unsubscribe(chain.getId());
        syncSupport.recordFailure(chain.getId(), chain.getIdentifier(), IndexerState.IndexerType.CANTON_STREAM,
                err instanceof Exception ex ? ex : new IllegalStateException(err), MAX_CONSECUTIVE_ERRORS);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private IndexerState getOrCreateIndexerState(ChainConfig chain) {
        return indexerStateRepository
                .findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.CANTON_STREAM)
                .orElseGet(() -> {
                    IndexerState s = new IndexerState();
                    s.setChainConfigId(chain.getId());
                    s.setIndexerType(IndexerState.IndexerType.CANTON_STREAM);
                    s.setStatus(IndexerState.IndexerStatus.ACTIVE);
                    return indexerStateRepository.save(s);
                });
    }

    private long resolveBeginOffset(IndexerState state) {
        String lastOffset = state.getLastSyncedSignature();
        if (lastOffset == null || lastOffset.isBlank()) return LEDGER_BEGIN;
        try {
            return Long.parseLong(lastOffset);
        } catch (NumberFormatException invalidLegacyOffset) {
            throw new IllegalStateException(
                    "Invalid Canton Ledger API v2 offset: " + lastOffset, invalidLegacyOffset);
        }
    }

    private static boolean isRegistryHoldingTemplate(String packageName, Identifier templateId) {
        return CantonRegistryModel.PACKAGE_NAME.equals(packageName)
                && CantonRegistryModel.HOLDING.getModuleName().equals(templateId.getModuleName())
                && CantonRegistryModel.HOLDING.getEntityName().equals(templateId.getEntityName());
    }

    /**
     * The holding a create adds, read from its CIP-0056 view. Empty unless it is a holding of the registry's
     * template signed by exactly the instrument's admin: other templates can implement the interface and
     * claim any instrument and amount.
     */
    static Optional<CantonHoldingMovements.Holding> registryHolding(CreatedEvent created) {
        if (!isRegistryHoldingTemplate(created.getPackageName(), created.getTemplateId())) {
            return Optional.empty();
        }
        DamlRecord view = created.getInterfaceViews().entrySet().stream()
                .filter(e -> CantonRegistryModel.HOLDING_INTERFACE.getModuleName().equals(e.getKey().getModuleName())
                        && CantonRegistryModel.HOLDING_INTERFACE.getEntityName().equals(e.getKey().getEntityName()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Canton holding " + created.getContractId() + " arrived without its interface view"));
        Map<String, Value> fields = view.getFieldsMap();
        Map<String, Value> instrumentFields = ((DamlRecord) fields.get("instrumentId")).getFieldsMap();
        CantonInstrument instrument = new CantonInstrument(
                ((Party) instrumentFields.get("admin")).getValue(),
                ((Text) instrumentFields.get("id")).getValue());
        if (!created.getSignatories().equals(Set.of(instrument.admin()))) {
            return Optional.empty();
        }
        return Optional.of(new CantonHoldingMovements.Holding(
                created.getContractId(),
                ((Party) fields.get("owner")).getValue(),
                instrument.address(),
                ((Numeric) fields.get("amount")).getValue()));
    }
}
