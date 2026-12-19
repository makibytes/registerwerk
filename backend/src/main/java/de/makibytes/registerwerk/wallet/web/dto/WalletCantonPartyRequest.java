package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Registers a party of a Canton participant as an operator wallet: an existing one ({@code partyId}), or,
 * without it, a newly allocated one. {@code chainConfigId} may be left out while exactly one Canton chain
 * is enabled.
 */
public record WalletCantonPartyRequest(
        @NotBlank @Size(max = 120) String name,
        UUID chainConfigId,
        // A party id: "<hint>::<namespace fingerprint>"; blank means allocate.
        @Size(max = 255) @Pattern(regexp = "|[A-Za-z0-9:_\\- ]{1,185}::1220[0-9a-f]{64}") String partyId
) {}
