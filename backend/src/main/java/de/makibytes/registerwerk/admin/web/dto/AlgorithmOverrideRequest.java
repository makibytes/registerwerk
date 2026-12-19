package de.makibytes.registerwerk.admin.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code minutes} is capped by {@code registerwerk.crypto.break-glass.max-minutes}; absent takes the default. */
public record AlgorithmOverrideRequest(
        @NotBlank @Size(max = 40) String algorithm,
        @NotBlank @Size(max = 500) String reason,
        @Min(1) @Max(10080) Integer minutes) {
}
