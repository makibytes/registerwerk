package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * The recovery key a registry smart account is to have.
 *
 * @param recoveryPublicKey 32 bytes, SLH-DSA-SHA2-128s; blank removes the recovery key
 * @param delaySeconds      wait between proposing and executing a recovery, 1 to 180 days; 0 when removing
 * @param signature         the new key's signature over the digest of {@code .../recovery/key/digest}; not needed there
 *                          and not when removing
 */
public record WalletRecoveryKeyRequest(
        @Pattern(regexp = "|(0x)?[0-9a-fA-F]{64}") String recoveryPublicKey,
        @PositiveOrZero long delaySeconds,
        @Size(max = 16000) @Pattern(regexp = "|(0x)?[0-9a-fA-F]+") String signature
) {}
