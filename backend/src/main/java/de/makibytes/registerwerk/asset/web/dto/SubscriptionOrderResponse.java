package de.makibytes.registerwerk.asset.web.dto;

import de.makibytes.registerwerk.asset.internal.SubscriptionOrder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record SubscriptionOrderResponse(
        UUID id,
        UUID assetId,
        UUID investorEntityId,
        String walletAddress,
        BigDecimal requestedAmount,
        BigDecimal allocatedAmount,
        String status,
        Instant submittedAt,
        Instant allocatedAt,
        UUID allocatedBy,
        Instant confirmedAt,
        UUID resultingHolderId,
        String rejectionReason,
        Instant acceptedAt,
        Instant allocationExpiresAt,
        BigDecimal amountDue,
        String paymentCurrency,
        BigDecimal paidAmount,
        BigDecimal refundDue,
        String paymentReference,
        LocalDate paymentValueDate,
        Instant paymentConfirmedAt,
        Instant settledAt,
        UUID settlementTxId,
        Instant lapsedAt,
        String releaseReason,
        // C7: why the mint of a SETTLEMENT_FAILED order did not happen (null otherwise)
        String settlementFailureReason,
        // Only the issuer's and operator's list fill this in (an investor's own orders leave it null).
        String investorName,
        // Only the investor's own list fills this in.
        String assetName,
        // Only the issuer's and operator's list fills this in, for a paid ERC-3643 order.
        IdentityRegistration identityRegistration
) {
    /** The investor still has to be registered in this deployment's identity registry before settlement. */
    public record IdentityRegistration(UUID deploymentId, UUID chainConfigId) {
    }

    public static SubscriptionOrderResponse from(SubscriptionOrder o) {
        return from(o, null);
    }

    public static SubscriptionOrderResponse from(SubscriptionOrder o, String investorName) {
        return from(o, investorName, null);
    }

    public static SubscriptionOrderResponse from(SubscriptionOrder o, String investorName, String assetName) {
        return new SubscriptionOrderResponse(
                o.getId(), o.getAssetId(), o.getInvestorEntityId(), o.getWalletAddress(),
                o.getRequestedAmount(), o.getAllocatedAmount(), o.getStatus().name(),
                o.getSubmittedAt(), o.getAllocatedAt(), o.getAllocatedBy(),
                o.getConfirmedAt(), o.getResultingHolderId(), o.getRejectionReason(),
                o.getAcceptedAt(), o.getAllocationExpiresAt(), o.getAmountDue(), o.getPaymentCurrency(),
                o.getPaidAmount(), o.getRefundDue(), o.getPaymentReference(), o.getPaymentValueDate(),
                o.getPaymentConfirmedAt(), o.getSettledAt(), o.getSettlementTxId(), o.getLapsedAt(),
                o.getReleaseReason(), o.getSettlementFailureReason(), investorName, assetName, null);
    }

    public SubscriptionOrderResponse awaiting(IdentityRegistration registration) {
        return new SubscriptionOrderResponse(id, assetId, investorEntityId, walletAddress, requestedAmount,
                allocatedAmount, status, submittedAt, allocatedAt, allocatedBy, confirmedAt, resultingHolderId,
                rejectionReason, acceptedAt, allocationExpiresAt, amountDue, paymentCurrency, paidAmount, refundDue,
                paymentReference, paymentValueDate, paymentConfirmedAt, settledAt, settlementTxId, lapsedAt,
                releaseReason, settlementFailureReason, investorName, assetName, registration);
    }
}
