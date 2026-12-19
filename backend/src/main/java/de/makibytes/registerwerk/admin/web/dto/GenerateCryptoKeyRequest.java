package de.makibytes.registerwerk.admin.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A key pair to make inside a custody (for example {@code PKCS11}); the key id becomes the token object's label and is
 * derived when blank.
 */
public record GenerateCryptoKeyRequest(
        @Size(max = 128) String kid,
        @NotBlank String purpose,
        @NotBlank String algorithm,
        @NotBlank @Size(max = 20) String provider) {
}
