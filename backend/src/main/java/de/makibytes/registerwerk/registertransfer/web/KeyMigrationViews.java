package de.makibytes.registerwerk.registertransfer.web;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItem;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCase;
import de.makibytes.registerwerk.registertransfer.internal.HolderKeyMigrationService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** Puts names to the ids of a key migration and a divergence case. */
@Component
class KeyMigrationViews {

    private final HolderKeyMigrationService service;
    private final AssetRepository assets;
    private final LegalEntityRepository entities;
    private final AssetDeploymentRepository deployments;

    KeyMigrationViews(HolderKeyMigrationService service, AssetRepository assets, LegalEntityRepository entities,
                      AssetDeploymentRepository deployments) {
        this.service = service;
        this.assets = assets;
        this.entities = entities;
        this.deployments = deployments;
    }

    /** @param staff whether the reader may see the identity evidence, which is personal data about the holder */
    KeyMigrationDtos.MigrationView view(HolderKeyMigration migration, boolean staff) {
        List<KeyMigrationDtos.ItemView> items = service.itemsOf(migration.getId()).stream()
                .map(this::item).toList();
        return new KeyMigrationDtos.MigrationView(migration.getId(), migration.getLegalEntityId(),
                entities.findById(migration.getLegalEntityId()).map(LegalEntity::getCurrentName).orElse(null),
                migration.getOldWalletAddress(), migration.getNewWalletAddress(), migration.getReason(),
                migration.getStatus(), migration.getNewWalletProof(), migration.getRequestedAt(),
                migration.getIdentityMethod(), staff ? migration.getIdentityEvidence() : null,
                migration.getIdentityVerifiedAt(), migration.getApprovedAt(), migration.getCompletedAt(),
                migration.getClosedReason(), items, service.stillHeldBy(migration));
    }

    private KeyMigrationDtos.ItemView item(HolderKeyMigrationItem item) {
        Asset asset = assets.findById(item.getAssetId()).orElse(null);
        String chain = item.getDeploymentId() == null ? null
                : deployments.findById(item.getDeploymentId()).map(d -> d.getChain().name()).orElse(null);
        return new KeyMigrationDtos.ItemView(item.getId(), item.getAssetId(), asset == null ? null : asset.getName(),
                asset == null ? null : asset.getIsin(), item.getDeploymentId(), chain, item.getMode(),
                item.getStatus(), item.getAmount(), item.getFreezeTxId() != null, item.getTxHash(), item.getNote());
    }

    KeyMigrationDtos.DivergenceView view(RegisterDivergenceCase divergence) {
        return new KeyMigrationDtos.DivergenceView(divergence.getId(), divergence.getAssetId(),
                assetName(divergence.getAssetId()), divergence.getDeploymentId(), divergence.getTxHash(),
                divergence.getFromAddress(), divergence.getToAddress(), divergence.getAmount(),
                divergence.getOccurredAt(), divergence.getDetectionReason(), divergence.getMigrationId(),
                divergence.getStatus(), divergence.getPauseOutcome(), divergence.getOpenedAt(),
                divergence.getResolvedAt(), divergence.getResolution());
    }

    String assetName(UUID assetId) {
        return assets.findById(assetId).map(Asset::getName).orElse(null);
    }
}
