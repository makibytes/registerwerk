package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Canton indexer — one stream per enabled chain, also for chains enabled later, after errors and from ERROR")
class CantonSubscriptionTest {

    private final ChainConfig chain = new ChainConfig();
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final IndexerStateRepository states = mock(IndexerStateRepository.class);
    private final CantonLedgerClient client = mock(CantonLedgerClient.class);
    private final CantonLedgerClient.Subscription subscription = mock(CantonLedgerClient.Subscription.class);
    private final IndexerState state = new IndexerState();
    private final CantonTransferSyncService indexer;

    CantonSubscriptionTest() {
        chain.setId(UUID.randomUUID());
        chain.setIdentifier("CANTON_DEVNET");
        chain.setChainType(ChainConfig.ChainType.CANTON);
        chain.setRpcUrl("grpc://participant:5001");
        state.setStatus(IndexerState.IndexerStatus.ACTIVE);
        when(states.findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.CANTON_STREAM))
                .thenReturn(Optional.of(state));
        when(states.save(any())).thenAnswer(call -> call.getArgument(0));
        BlockchainClientRegistry registry = mock(BlockchainClientRegistry.class);
        when(registry.getCantonClientByIdentifier("CANTON_DEVNET")).thenReturn(client);
        when(client.subscribeInterface(any(), anyLong(), any(), any())).thenReturn(subscription);
        indexer = new CantonTransferSyncService(registry, chains, states, mock(TokenTransferRepository.class),
                mock(CantonHoldingSnapshotRepository.class), mock(AssetDeploymentRepository.class),
                new IndexerSyncSupport(mock(PlatformTransactionManager.class), states), new SimpleMeterRegistry());
    }

    private void enabled(ChainConfig... configs) {
        when(chains.findByEnabledTrue()).thenReturn(List.of(configs));
    }

    @SuppressWarnings("unchecked")
    private Consumer<Throwable> errorHandler(int subscriptions) {
        ArgumentCaptor<Consumer<Throwable>> onError = ArgumentCaptor.forClass(Consumer.class);
        verify(client, times(subscriptions)).subscribeInterface(any(), anyLong(), any(), onError.capture());
        return onError.getValue();
    }

    @Test
    void followsAChainEnabledAfterStartOnce() {
        enabled();
        indexer.subscribeEnabledChains();
        verify(client, never()).subscribeInterface(any(), anyLong(), any(), any());

        enabled(chain);
        indexer.subscribeEnabledChains();
        indexer.subscribeEnabledChains();

        errorHandler(1);
    }

    @Test
    void reconnectsAfterABrokenStreamAlsoWhenTheIndexerIsInError() {
        enabled(chain);
        indexer.subscribeEnabledChains();
        errorHandler(1).accept(new IllegalStateException("stream broke"));
        verify(subscription).close();
        // The monitor marks a chain that never synced as ERROR; it must still be followed.
        state.setStatus(IndexerState.IndexerStatus.ERROR);

        indexer.subscribeEnabledChains();

        errorHandler(2);
    }

    @Test
    void theHeartbeatTrustsOnlyAStreamThatStayedUp() {
        enabled(chain);
        state.setStatus(IndexerState.IndexerStatus.ERROR);
        state.setLastError("No sync has ever run");
        indexer.subscribeEnabledChains();

        indexer.heartbeat();

        assertThat(state.getStatus()).as("just subscribed").isEqualTo(IndexerState.IndexerStatus.ERROR);
    }

    @Test
    void closesTheStreamOfADisabledChain() {
        enabled(chain);
        indexer.subscribeEnabledChains();

        enabled();
        indexer.subscribeEnabledChains();

        verify(subscription).close();
    }
}
