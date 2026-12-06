import type { CurrencyTotal } from './lending/portfolio.util';

/**
 * The register counts whole units. A holding's `nominalAmount` field is that unit count; money only
 * appears once it is multiplied by the value of one unit (the asset's denomination, or the bond's face
 * value where the backend reports one). Never show a unit count next to a currency.
 */
export interface UnitHolding {
  /** Units held (the field keeps its historical name). */
  nominalAmount: number;
  currency: string | null;
  /** Value of one unit in `currency`, null when the asset has none. */
  denomination: number | null;
}

/** Units x unit value, rounded to 6 decimals; null when the unit has no value (or the value is unusable). */
export function nominalValue(units: number, denomination: number | null | undefined): number | null {
  if (denomination == null || !Number.isFinite(denomination) || denomination <= 0 || !Number.isFinite(units)) {
    return null;
  }
  return Math.round(units * denomination * 1e6) / 1e6;
}

/** Nominal value of a holding, null when it cannot be priced or has no currency. */
export function holdingNominal(h: UnitHolding): number | null {
  return h.currency ? nominalValue(h.nominalAmount, h.denomination) : null;
}

/**
 * Nominal totals per currency from the holdings whose unit has a value. Currencies are never added
 * together; holdings that cannot be priced are counted in `unpriced` instead of being added as units.
 */
export function nominalTotals(rows: readonly UnitHolding[]): { totals: CurrencyTotal[]; unpriced: number } {
  const totals = new Map<string, number>();
  let unpriced = 0;
  for (const r of rows) {
    const value = holdingNominal(r);
    if (value === null || !r.currency) {
      unpriced++;
      continue;
    }
    totals.set(r.currency, Math.round(((totals.get(r.currency) ?? 0) + value) * 1e6) / 1e6);
  }
  return { totals: [...totals.entries()].map(([currency, total]) => ({ currency, total })), unpriced };
}
