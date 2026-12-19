package de.makibytes.registerwerk.wallet.web.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One key of a wallet. {@code algorithmState} is what the crypto policy currently says about the algorithm, so the
 * portal can flag a key whose algorithm was declared deprecated or broken.
 */
public record WalletKeyResponse(
        UUID id,
        String keyType,
        String algorithmFamily,
        boolean quantumResistant,
        String algorithmState,
        String custodyType,
        String keyRef,
        String publicKey,
        String role,
        String state,
        Instant createdAt,
        Instant retiredAt
) {}
