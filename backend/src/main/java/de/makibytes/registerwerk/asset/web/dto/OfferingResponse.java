package de.makibytes.registerwerk.asset.web.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record OfferingResponse(
        UUID assetId,
        String assetNumber,
        String name,
        String isin,
        String tokenStandard,
        String status,
        String issuerName,
        // In the unit of an order's requested amount; null when there is no minimum.
        BigDecimal minInvestment,
        // The wallets an order may name; empty until the company has bound one.
        List<String> wallets
) {}
