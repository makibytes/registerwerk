package de.makibytes.registerwerk.admin.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param replacementKid a PENDING key of the same purpose and algorithm to activate in the same step; mandatory when
 *                       the compromised key is the active one the audit trail signs with
 */
public record CompromiseCryptoKeyRequest(@NotBlank @Size(max = 500) String reason,
                                         @Size(max = 128) String replacementKid) {
}
