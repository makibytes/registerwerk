package de.makibytes.registerwerk.wallet.web.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record WalletResponse(
        UUID id,
        String name,
        String type,
        String accountModel,
        String address,
        String custodyType,
        String keyReference,
        List<UUID> defaultForChains,
        List<WalletRoleAssignmentResponse> roles,
        List<WalletKeyResponse> keys,
        Instant createdAt,
        Instant updatedAt
) {}
