package de.makibytes.registerwerk.admin.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param publicKey base64 X.509 SubjectPublicKeyInfo (what {@code openssl pkey -pubout -outform DER} prints); may be
 *                  left out for a cloud-KMS key, whose public key the backend then reads from the KMS
 * @param keyRef    where the private key lives: a PKCS#11 URI, a KMS key version name, ... (never key material)
 */
public record RegisterCryptoKeyRequest(
        @Size(max = 128) String kid,
        @NotBlank String purpose,
        @NotBlank String algorithm,
        @NotBlank @Size(max = 20) String provider,
        @Size(max = 512) String keyRef,
        @Size(max = 20_000) String publicKey) {
}
