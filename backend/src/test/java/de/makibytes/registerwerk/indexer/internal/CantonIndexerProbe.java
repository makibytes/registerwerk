package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The real Canton indexer subscribed to a participant, with its writes kept in memory. */
public final class CantonIndexerProbe implements AutoCloseable {

    private final CantonTransferSyncService indexer;
    private final List<TokenTransfer> transfers;
    private final IndexerState state;

    private CantonIndexerProbe(CantonTransferSyncService indexer, List<TokenTransfer> transfers, IndexerState state) {
        this.indexer = indexer;
        this.transfers = transfers;
        this.state = state;
    }

    public static CantonIndexerProbe start(ChainConfig chain, CantonLedgerClient client, AssetDeployment deployment) {
        BlockchainClientRegistry registry = mock(BlockchainClientRegistry.class);
        when(registry.getCantonClientByIdentifier(chain.getIdentifier())).thenReturn(client);
        ChainConfigRepository chains = mock(ChainConfigRepository.class);
        chain.setRpcUrl("grpc://sandbox"); // the client below is already connected
        when(chains.findByEnabledTrue()).thenReturn(List.of(chain));

        IndexerState state = new IndexerState();
        state.setChainConfigId(chain.getId());
        state.setIndexerType(IndexerState.IndexerType.CANTON_STREAM);
        state.setStatus(IndexerState.IndexerStatus.ACTIVE);
        IndexerStateRepository states = mock(IndexerStateRepository.class);
        when(states.findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.CANTON_STREAM))
                .thenReturn(Optional.of(state));
        when(states.save(any())).thenAnswer(call -> call.getArgument(0));

        List<TokenTransfer> transfers = new CopyOnWriteArrayList<>();
        TokenTransferRepository transferRepository = mock(TokenTransferRepository.class);
        when(transferRepository.save(any())).thenAnswer(call -> {
            transfers.add(call.getArgument(0));
            return call.getArgument(0);
        });

        Map<String, CantonHoldingSnapshot> snapshots = new ConcurrentHashMap<>();
        CantonHoldingSnapshotRepository snapshotRepository = mock(CantonHoldingSnapshotRepository.class);
        when(snapshotRepository.findById(any()))
                .thenAnswer(call -> Optional.ofNullable(snapshots.get(call.<String>getArgument(0))));
        when(snapshotRepository.save(any())).thenAnswer(call -> {
            CantonHoldingSnapshot snapshot = call.getArgument(0);
            snapshots.put(snapshot.getContractId(), snapshot);
            return snapshot;
        });
        org.mockito.Mockito.doAnswer(call -> snapshots.remove(call.<String>getArgument(0)))
                .when(snapshotRepository).deleteById(any());

        AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
        when(deployments.findByChainConfigId(chain.getId())).thenReturn(List.of(deployment));

        CantonTransferSyncService indexer = new CantonTransferSyncService(registry, chains, states,
                transferRepository, snapshotRepository, deployments,
                new IndexerSyncSupport(mock(PlatformTransactionManager.class), states), new SimpleMeterRegistry());
        indexer.subscribeEnabledChains();
        return new CantonIndexerProbe(indexer, transfers, state);
    }

    /** The booked rows once at least {@code count} arrived and no further one followed for two seconds. */
    public List<TokenTransfer> await(int count) {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(1));
        while (transfers.size() < count && Instant.now().isBefore(deadline)) {
            LockSupport.parkNanos(Duration.ofMillis(200).toNanos());
        }
        LockSupport.parkNanos(Duration.ofSeconds(2).toNanos());
        return List.copyOf(transfers);
    }

    public IndexerState.IndexerStatus status() {
        return state.getStatus();
    }

    @Override
    public void close() {
        indexer.stopSubscriptions();
    }
}
