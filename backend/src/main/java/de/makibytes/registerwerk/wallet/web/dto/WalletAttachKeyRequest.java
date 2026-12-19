package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Registers an existing, non-exportable Ed25519 key of a PKCS#11 token or a cloud KMS as a Solana or Stellar wallet.
 * The address is derived from the public key. A cloud KMS reports its public key itself (a supplied one must match); a
 * PKCS#11 token does not, so {@code publicKey} (32 bytes, hex) is required there.
 */
public record WalletAttachKeyRequest(
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Pattern(regexp = "SOLANA|STELLAR") String type,
        @NotBlank @Pattern(regexp = "PKCS11|KMS") String custodyType,
        @NotBlank @Size(max = 255) String keyReference,
        @Pattern(regexp = "|(0x)?[0-9a-fA-F]{64}") String publicKey
) {}
