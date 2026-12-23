package de.makibytes.registerwerk.erc3643.web.dto;

import java.time.Instant;
import java.util.UUID;

public record IdentityRegistrationRequestResponse(
    UUID id,
    UUID entityId,
    String entityName,
    UUID assetId,
    String assetName,
    String assetNumber,
    UUID deploymentId,
    String chain,
    String network,
    /** Needed by the operator to register the wallet. */
    UUID chainConfigId,
    String walletAddress,
    String note,
    String status,
    Instant requestedAt,
    Instant decidedAt,
    String decisionReason
) {}
