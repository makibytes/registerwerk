package de.makibytes.registerwerk.indexer.web;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.internal.IndexerAdminService;
import de.makibytes.registerwerk.indexer.web.dto.IndexerStateResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Compliance officers and auditors read this list but not the chain endpoints, so it names the chain itself. */
class IndexerAdminControllerTest {

    private final IndexerStateRepository states = mock(IndexerStateRepository.class);
    private final ChainConfigRepository chainConfigs = mock(ChainConfigRepository.class);
    private final IndexerAdminController controller =
            new IndexerAdminController(states, mock(IndexerAdminService.class), chainConfigs);

    @Test
    void listNamesEachIndexersChain() {
        ChainConfig chain = new ChainConfig();
        chain.setId(UUID.randomUUID());
        chain.setDisplayName("Ethereum Sepolia");
        when(chainConfigs.findAll()).thenReturn(List.of(chain));
        IndexerState known = state(chain.getId());
        IndexerState orphan = state(UUID.randomUUID());
        when(states.findAll()).thenReturn(List.of(known, orphan));

        List<IndexerStateResponse> body = controller.list().getBody();

        assertThat(body).extracting(IndexerStateResponse::chainName).containsExactly("Ethereum Sepolia", null);
    }

    private static IndexerState state(UUID chainConfigId) {
        IndexerState state = new IndexerState();
        state.setId(UUID.randomUUID());
        state.setChainConfigId(chainConfigId);
        state.setIndexerType(IndexerState.IndexerType.EVM_RPC);
        state.setStatus(IndexerState.IndexerStatus.ACTIVE);
        return state;
    }
}
