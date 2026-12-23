package de.makibytes.registerwerk.erc3643.web.dto;

import java.util.List;

/** The caller's own wallets and requests for one deployment. Other holders never appear. */
public record OwnIdentityStatusResponse(
    boolean registryKnown,
    List<IdentityRegistryEntryResponse> registrations,
    List<IdentityRegistrationRequestResponse> requests
) {}
