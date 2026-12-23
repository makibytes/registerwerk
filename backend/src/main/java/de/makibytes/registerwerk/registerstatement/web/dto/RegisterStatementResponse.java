package de.makibytes.registerwerk.registerstatement.web.dto;

import de.makibytes.registerwerk.registerstatement.internal.RegisterStatementQueryService.Listed;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One issued statement for the registry's staff. {@code id} is the printed verification number and
 * {@code contentDigest} the printed digest.
 */
public record RegisterStatementResponse(
        UUID id,
        UUID holderId,
        UUID assetId,
        String assetName,
        UUID investorId,
        String investorName,
        String trigger,
        BigDecimal nominalAmount,
        String walletAddress,
        String contentDigest,
        String deliveryStatus,
        String deliveryError,
        Instant issuedAt,
        Instant deliveredAt
) {
    public static RegisterStatementResponse from(Listed listed) {
        var s = listed.statement();
        return new RegisterStatementResponse(s.getId(), s.getHolderId(), s.getAssetId(), listed.assetName(),
                s.getInvestorId(), listed.investorName(), s.getTrigger().name(), s.getNominalAmount(),
                s.getWalletAddress(), s.getContentHash(), s.getDeliveryStatus().name(), s.getDeliveryError(),
                s.getIssuedAt(), s.getDeliveredAt());
    }
}
