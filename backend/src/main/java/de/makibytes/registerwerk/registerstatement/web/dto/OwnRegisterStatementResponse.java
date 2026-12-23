package de.makibytes.registerwerk.registerstatement.web.dto;

import de.makibytes.registerwerk.registerstatement.internal.RegisterStatementQueryService.Listed;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One of the caller's own statements. {@code id} is the printed verification number and {@code contentDigest}
 * the printed digest. Why a delivery failed is for the registry's staff only.
 */
public record OwnRegisterStatementResponse(
        UUID id,
        UUID assetId,
        String assetName,
        String isin,
        String trigger,
        BigDecimal nominalAmount,
        String walletAddress,
        String contentDigest,
        String deliveryStatus,
        Instant issuedAt
) {
    public static OwnRegisterStatementResponse from(Listed listed) {
        var s = listed.statement();
        return new OwnRegisterStatementResponse(s.getId(), s.getAssetId(), listed.assetName(), listed.isin(),
                s.getTrigger().name(), s.getNominalAmount(), s.getWalletAddress(), s.getContentHash(),
                s.getDeliveryStatus().name(), s.getIssuedAt());
    }
}
