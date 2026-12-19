package de.makibytes.registerwerk.chain.web.dto;

import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The whole editable state of a capability: what is not sent is cleared, so a stale form cannot keep an old hash. */
public record ChainCapabilityUpdateRequest(
        @NotNull ChainCryptoCapability.Status status,
        @Size(max = 80) String accountClassHash,
        @Size(max = 500) String note) {
}
