package de.makibytes.registerwerk.wallet.web.dto;

import java.util.UUID;

/** The wallet holds {@code role} on the chain. */
public record WalletRoleAssignmentResponse(UUID chainConfigId, String role) {}
