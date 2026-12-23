package de.makibytes.registerwerk.asset.web.dto;

import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Request payload to initiate a new asset deployment.
 *
 * @param underlyingAssetId for ERC-4626 and ERC-7540 vaults only: the ERC-20 asset the vault takes deposits in. It
 *                          must already be deployed on the same chain and network. Kept for a later retry.
 */
public record DeploymentCreateRequest(
    @NotNull Chain chain,
    @NotNull Network network,
    UUID underlyingAssetId
) {}
