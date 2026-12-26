package de.makibytes.registerwerk.corporateactions.web.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The registry's proposal to repay part of a bond's nominal on a coupon date.
 *
 * @param amountPerUnit repaid on each unit; less than what a unit is still owed
 */
public record ProposePartialRedemptionRequest(
        @NotNull UUID assetId,
        @NotNull LocalDate paymentDate,
        @NotNull @Positive BigDecimal amountPerUnit,
        @Size(max = 2000) String notes
) {
}
