package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.shared.Money;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * What one register unit is worth: the bond face value, else the asset's denomination.
 *
 * <p>The register counts whole units ({@code RegisterUnits}), while the issue size is a money amount
 * (the total nominal amount in the asset's currency). This class is the one place that turns units
 * into money, so the allocation cap, the amount due and the screens agree.
 */
final class UnitNominal {

    private UnitNominal() {
    }

    /**
     * Nominal value of one unit: what the bond still owes on it (its {@code faceValue} less partial redemptions)
     * if the bond terms carry one, else {@code denomination}.
     */
    static Optional<BigDecimal> of(Asset asset, AssetBondTerms terms) {
        if (terms != null && terms.getFaceValue() != null && terms.getFaceValue().signum() > 0) {
            return Optional.of(terms.getOutstandingNominal());
        }
        BigDecimal denomination = asset.getDenomination();
        return denomination != null && denomination.signum() > 0 ? Optional.of(denomination) : Optional.empty();
    }

    /** The unit nominal, or a message that names what is missing (mapped to 409 by the caller). */
    static BigDecimal require(Asset asset, AssetBondTerms terms, String what) {
        return of(asset, terms).orElseThrow(() -> new InvalidStateTransitionException(
                what + " needs the value of one unit: set the asset's denomination (or the bond's face value) first"));
    }

    /** Currency of the unit nominal: the bond terms' currency, else the asset's. */
    static String currency(Asset asset, AssetBondTerms terms) {
        return terms != null && terms.getCurrencyIso() != null ? terms.getCurrencyIso() : asset.getCurrency();
    }

    /** {@code units x nominal x issuePrice} (issue price defaults to 1 = 100 %), rounded in minor units. */
    static BigDecimal amountDue(BigDecimal units, BigDecimal nominal, AssetBondTerms terms, String currency) {
        if (currency == null || currency.isBlank()) {
            throw new InvalidStateTransitionException(
                    "The amount due needs the asset's currency: set it (or the bond terms' currency) first");
        }
        BigDecimal price = terms != null && terms.getIssuePrice() != null ? terms.getIssuePrice() : BigDecimal.ONE;
        return Money.round(units.multiply(nominal).multiply(price), currency);
    }

    /** An issue size that is not a whole number of units cannot be allocated completely. */
    static void requireWholeUnits(BigDecimal issueSize, BigDecimal denomination) {
        if (issueSize == null || denomination == null || denomination.signum() <= 0) {
            return;
        }
        if (issueSize.remainder(denomination).signum() != 0) {
            throw new IllegalArgumentException("The issue size " + issueSize.toPlainString()
                    + " is not a whole multiple of the denomination " + denomination.toPlainString());
        }
    }
}
