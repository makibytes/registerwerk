package de.makibytes.registerwerk.crypto.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CompromiseCryptoKeyRequest(@NotBlank @Size(max = 500) String reason) {
}
