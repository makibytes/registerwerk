package de.makibytes.registerwerk.wallet.web.dto;

import java.util.UUID;

public record WalletDefaultResponse(
        UUID chainConfigId,
        String chainIdentifier,
        String chainDisplayName,
        String role,
        UUID walletId,
        String walletName,
        String walletAddress
) {}
