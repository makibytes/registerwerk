package de.makibytes.registerwerk.erc3643.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The reason is shown to the company that asked. */
public record RejectIdentityRegistrationRequest(@NotBlank @Size(max = 1000) String reason) {}
