package de.makibytes.registerwerk.chain.web.dto;

import java.time.Instant;
import java.util.List;

/**
 * What the portals show in the emergency banner. {@code level} is OK unless an algorithm is declared BROKEN, and then
 * BROKEN. The chain list is only filled for operator roles: it is operational detail a customer does not need.
 */
public record CryptoStatusResponse(
        String level,
        List<String> brokenAlgorithms,
        List<String> deprecatedAlgorithms,
        List<Window> breakGlass,
        List<BlockedChain> blockedChains) {

    public record Window(String algorithm, String reason, Instant expiresAt) { }

    public record BlockedChain(String chainIdentifier, String chainDisplayName, String accountModel, String scheme,
                               boolean overridden) { }
}
