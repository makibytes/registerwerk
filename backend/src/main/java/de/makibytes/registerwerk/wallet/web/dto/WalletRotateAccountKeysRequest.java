package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The keys a registry smart account is to require from now on; see {@link WalletAttachSmartAccountRequest}. */
public record WalletRotateAccountKeysRequest(
        @NotBlank @Pattern(regexp = "PKCS11|KMS") String custodyType,
        @NotBlank @Size(max = 255) String ecdsaKeyReference,
        @Pattern(regexp = "|0x[0-9a-fA-F]{40}") String ecdsaAddress,
        @NotBlank @Size(max = 255) String pqKeyReference,
        @Pattern(regexp = "|(0x)?[0-9a-fA-F]{64}") String pqPublicKey
) {}
