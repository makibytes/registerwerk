package de.makibytes.registerwerk.deployment.api;

public enum VaultRequestStatus {
    PENDING,
    /** Fulfilled at a struck NAV: claimable on-chain by its controller (ERC-7540). */
    FULFILLED,
    CANCELLED,
    /** Registry force-cancel of a pending request on a legal basis ({@code ForcedRequestCancelled}): the
     *  escrow went to a destination named per case, not back to the owner. */
    FORCE_CANCELLED,
    /** Registry released the unclaimed part of a fulfilled request to a named destination on a legal
     *  basis ({@code ForcedClaimableRelease}). */
    FORCE_RELEASED
}
