package de.makibytes.registerwerk.trading.web.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One party's view of a trade that settles delivery versus payment: the terms to sign, and what the chain shows at
 * its newest block. Amounts are token base units as decimal strings - they do not fit a JSON number.
 */
public record TradeDvpResponse(
        UUID executionId,
        String side,
        long chainId,
        String chainName,
        String settlementContract,
        String clientRef,
        String tradeId,
        String sellerWallet,
        String buyerWallet,
        String assetToken,
        String assetAmount,
        String paymentToken,
        String paymentAmount,
        int paymentDecimals,
        String currency,
        Instant expiresAt,
        String termsHash,
        // NONE, LOCKED, SETTLED or CANCELLED; null while the chain cannot be read.
        String chainState,
        boolean expired,
        String problem,
        // Why the compliance gates do not allow the signature that is due; null if they do.
        String refusal) {
}
