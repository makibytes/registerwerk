package de.makibytes.registerwerk.erc3643.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record FileIdentityRegistrationRequest(
    @NotNull UUID assetId,
    @NotNull UUID deploymentId,
    @NotBlank @Pattern(regexp = "0x[0-9a-fA-F]{40}", message = "must be an EVM address") String walletAddress,
    @Size(max = 1000) String note
) {}
