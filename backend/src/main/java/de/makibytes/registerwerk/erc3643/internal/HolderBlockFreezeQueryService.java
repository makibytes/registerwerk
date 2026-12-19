package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.kyc.api.HolderBlock;
import de.makibytes.registerwerk.kyc.api.HolderBlockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What has arrived on chain for the Sperrvermerke in force: one entry per block, deployment and wallet, as
 * {@link SperrvermerkFreezeService} tracks it. Read only; the register-level block applies whatever this says.
 */
@Service
public class HolderBlockFreezeQueryService {

    /** {@code assetName}, {@code chain} and {@code network} are null if the deployment no longer resolves. */
    public record FreezeStatusView(UUID holderBlockId, UUID deploymentId, String assetName, String chain,
                                   String network, String walletAddress, String status, String detail,
                                   String txHash, int attempts, Instant updatedAt, Instant verifiedAt) {
    }

    private final HolderBlockRepository blocks;
    private final HolderBlockFreezeRepository freezes;
    private final AssetDeploymentRepository deployments;
    private final AssetLookupPort assets;

    HolderBlockFreezeQueryService(HolderBlockRepository blocks, HolderBlockFreezeRepository freezes,
            AssetDeploymentRepository deployments, AssetLookupPort assets) {
        this.blocks = blocks;
        this.freezes = freezes;
        this.deployments = deployments;
        this.assets = assets;
    }

    @Transactional(readOnly = true)
    public List<FreezeStatusView> freezesOfBlocksInForce() {
        List<UUID> inForce = blocks.findByStatusInOrderByCreatedAtDesc(HolderBlock.BLOCKING).stream()
                .map(HolderBlock::getId).toList();
        if (inForce.isEmpty()) {
            return List.of();
        }
        return freezes.findByHolderBlockIdIn(inForce).stream().map(this::view).toList();
    }

    private FreezeStatusView view(HolderBlockFreeze freeze) {
        AssetDeployment deployment = deployments.findById(freeze.getDeploymentId()).orElse(null);
        String assetName = deployment == null ? null
                : assets.findById(deployment.getAssetId()).map(AssetLookupPort.AssetInfo::name).orElse(null);
        return new FreezeStatusView(freeze.getHolderBlockId(), freeze.getDeploymentId(), assetName,
                deployment == null ? null : String.valueOf(deployment.getChain()),
                deployment == null ? null : String.valueOf(deployment.getNetwork()),
                freeze.getWalletAddress(), freeze.getStatus().name(), freeze.getDetail(), freeze.getTxHash(),
                freeze.getAttempts(), freeze.getUpdatedAt(), freeze.getVerifiedAt());
    }
}
