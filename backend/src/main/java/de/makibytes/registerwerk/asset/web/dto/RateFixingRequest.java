package de.makibytes.registerwerk.asset.web.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/** The reference rate of one period as a fraction (0.025 for 2.5 %). */
public record RateFixingRequest(@NotNull @Digits(integer = 1, fraction = 8) BigDecimal referenceRate) {
}
