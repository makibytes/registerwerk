package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * A deployed registry smart account with its two keys, both held in the same kind of custody.
 *
 * @param address           the account contract
 * @param ecdsaKeyReference PKCS#11 alias or KMS key version of the secp256k1 key
 * @param ecdsaAddress      its address; required for a PKCS#11 token, checked against the KMS key otherwise
 * @param pqKeyReference    PKCS#11 URI or KMS key version of the SLH-DSA-SHA2-128s key
 * @param pqPublicKey       32 bytes; required when the custody cannot report it (a PKCS#11 token)
 * @param recoveryPublicKey 32 bytes, the SLH-DSA key the account was deployed with as its recovery key; blank when it
 *                          has none. An account with any other recovery key is refused
 */
public record WalletAttachSmartAccountRequest(
        @NotBlank @Size(max = 120) String name,
        @NotNull UUID chainConfigId,
        @NotBlank @Pattern(regexp = "0x[0-9a-fA-F]{40}") String address,
        @NotBlank @Pattern(regexp = "PKCS11|KMS") String custodyType,
        @NotBlank @Size(max = 255) String ecdsaKeyReference,
        @Pattern(regexp = "|0x[0-9a-fA-F]{40}") String ecdsaAddress,
        @NotBlank @Size(max = 255) String pqKeyReference,
        @Pattern(regexp = "|(0x)?[0-9a-fA-F]{64}") String pqPublicKey,
        @Pattern(regexp = "|(0x)?[0-9a-fA-F]{64}") String recoveryPublicKey
) {}
