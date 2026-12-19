package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.kyc.api.HolderBlock;
import de.makibytes.registerwerk.kyc.api.HolderBlockRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Sperrvermerk — on-chain freeze status per deployment")
class HolderBlockFreezeQueryServiceTest {

    @Mock private HolderBlockRepository blocks;
    @Mock private HolderBlockFreezeRepository freezes;
    @Mock private AssetDeploymentRepository deployments;
    @Mock private AssetLookupPort assets;
    @InjectMocks private HolderBlockFreezeQueryService service;

    @Test
    @DisplayName("names the asset and chain of every freeze of a block in force")
    void freezesOfBlocksInForce() {
        UUID blockId = UUID.randomUUID(), deploymentId = UUID.randomUUID(), assetId = UUID.randomUUID();
        HolderBlock block = mock(HolderBlock.class);
        when(block.getId()).thenReturn(blockId);
        when(blocks.findByStatusInOrderByCreatedAtDesc(HolderBlock.BLOCKING)).thenReturn(List.of(block));
        HolderBlockFreeze row = new HolderBlockFreeze(blockId, deploymentId, "0xabc");
        row.transitionTo(HolderBlockFreeze.Status.UNSUPPORTED_ON_CHAIN, "Solana has no automated freeze");
        when(freezes.findByHolderBlockIdIn(List.of(blockId))).thenReturn(List.of(row));
        AssetDeployment deployment = mock(AssetDeployment.class);
        when(deployment.getAssetId()).thenReturn(assetId);
        when(deployment.getChain()).thenReturn(Chain.SOLANA);
        when(deployment.getNetwork()).thenReturn(Network.TESTNET);
        when(deployments.findById(deploymentId)).thenReturn(Optional.of(deployment));
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(
                assetId, "Green Bond", null, null, null, null, null, null, null)));

        assertThat(service.freezesOfBlocksInForce()).singleElement().satisfies(view -> {
            assertThat(view.holderBlockId()).isEqualTo(blockId);
            assertThat(view.assetName()).isEqualTo("Green Bond");
            assertThat(view.chain()).isEqualTo("SOLANA");
            assertThat(view.status()).isEqualTo("UNSUPPORTED_ON_CHAIN");
            assertThat(view.detail()).isEqualTo("Solana has no automated freeze");
            assertThat(view.walletAddress()).isEqualTo("0xabc");
        });
    }

    @Test
    @DisplayName("no block in force: nothing is read")
    void noBlockInForce() {
        when(blocks.findByStatusInOrderByCreatedAtDesc(HolderBlock.BLOCKING)).thenReturn(List.of());

        assertThat(service.freezesOfBlocksInForce()).isEmpty();
        verifyNoInteractions(freezes, deployments, assets);
    }
}
