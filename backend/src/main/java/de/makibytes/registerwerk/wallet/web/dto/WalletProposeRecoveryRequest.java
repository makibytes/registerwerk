package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Keys to replace a registry smart account's current ones, and the recovery key's signature over the digest of
 * {@code .../recovery/digest} for exactly these keys.
 */
public record WalletProposeRecoveryRequest(
        @NotNull @Valid WalletRotateAccountKeysRequest keys,
        @NotBlank @Size(max = 16000) @Pattern(regexp = "(0x)?[0-9a-fA-F]+") String signature
) {}
