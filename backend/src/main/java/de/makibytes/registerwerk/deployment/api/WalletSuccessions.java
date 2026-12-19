package de.makibytes.registerwerk.deployment.api;

import java.util.Map;
import java.util.UUID;

/**
 * The register wallets of an asset that have been replaced by another (a holder key migration). A position read from
 * the transfer history before the replacement belongs to the successor, which is the wallet the register entry names.
 */
public interface WalletSuccessions {

    WalletSuccessions NONE = assetId -> Map.of();

    /** Replaced wallet to successor, lower-cased, oldest replacement first (iteration order matters for chains). */
    Map<String, String> successorsOf(UUID assetId);
}
