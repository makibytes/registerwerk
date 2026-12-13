package de.makibytes.registerwerk.registertransfer.internal;

import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.deployment.api.WalletSuccessions;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItemRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The wallets replaced by completed key migrations. */
@Component
class KeyMigrationSuccessions implements WalletSuccessions {

    private final HolderKeyMigrationItemRepository items;
    private final AssetHolderRepository holders;

    KeyMigrationSuccessions(HolderKeyMigrationItemRepository items, AssetHolderRepository holders) {
        this.items = items;
        this.holders = holders;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> successorsOf(UUID assetId) {
        Map<String, String> successors = new LinkedHashMap<>();
        for (Object[] change : items.completedWalletChanges(assetId)) {
            String replaced = (String) change[0];
            // A replaced wallet that has an entry of its own again is somebody's wallet, not an alias.
            if (holders.findActiveByAssetIdAndWalletAddress(assetId, replaced).isEmpty()) {
                successors.put(replaced.toLowerCase(Locale.ROOT), ((String) change[1]).toLowerCase(Locale.ROOT));
            }
        }
        return successors;
    }
}
