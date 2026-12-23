package de.makibytes.registerwerk.asset.web.dto;

import de.makibytes.registerwerk.deployment.api.AssetCouponPayment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One row of a bond's coupon schedule. {@code amountPerUnit} is null for an unfixed floating coupon, whose rate is
 * recorded from {@code fixingDate} on ({@code fixingDate} is null for a fixed-rate bond).
 */
public record CouponScheduleEntryResponse(
        UUID id,
        int periodNo,
        LocalDate periodStart,
        LocalDate periodEnd,
        LocalDate announcementDate,
        LocalDate recordDate,
        LocalDate paymentDate,
        BigDecimal dayCountFraction,
        BigDecimal amountPerUnit,
        String couponStatus,
        LocalDate paidDate,
        int scheduleVersion,
        LocalDate fixingDate,
        BigDecimal referenceRateValue) {

    public static CouponScheduleEntryResponse from(AssetCouponPayment p, LocalDate fixingDate) {
        return new CouponScheduleEntryResponse(p.getId(), p.getPeriodNo(), p.getPeriodStart(), p.getPeriodEnd(),
                p.getAnnouncementDate(), p.getRecordDate(), p.getScheduledDate(), p.getDayCountFraction(),
                p.getAmountPerUnit(), p.getCouponStatus().name(), p.getPaidDate(), p.getScheduleVersion(),
                p.getRateFixingDate() != null ? p.getRateFixingDate() : fixingDate, p.getReferenceRateValue());
    }
}
