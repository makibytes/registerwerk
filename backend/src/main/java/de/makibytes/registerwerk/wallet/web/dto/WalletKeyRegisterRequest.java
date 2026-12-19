package de.makibytes.registerwerk.wallet.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A key to record beside a wallet's primary key. Nothing is generated or imported: only the algorithm, where the
 * private key lives and, for a key held elsewhere, its public key.
 */
public record WalletKeyRegisterRequest(
        /** An algorithm id of the crypto registry, e.g. {@code ml-dsa-65} or {@code falcon-512}. */
        @NotBlank @Size(max = 40) String keyType,
        /** {@code EXTERNAL}, {@code PKCS11} or {@code KMS}. */
        @NotBlank String custodyType,
        /** PKCS#11 alias or KMS key version; optional for EXTERNAL. */
        @Size(max = 255) String keyRef,
        /** The public key in hex; required for EXTERNAL. */
        @Size(max = 20000) String publicKey,
        /** {@code RECOVERY} or {@code COSIGNER}. */
        @NotNull String role
) {}
