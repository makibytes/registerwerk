import { describe, expect, it } from 'vitest';
import { holdingNominal, nominalTotals, nominalValue } from './units.util';

describe('units.util', () => {
  it('multiplies units by the unit value', () => {
    expect(nominalValue(6000, 1000)).toBe(6_000_000);
    expect(nominalValue(3, 250.5)).toBe(751.5);
  });

  it('has no nominal without a usable unit value', () => {
    expect(nominalValue(6000, null)).toBeNull();
    expect(nominalValue(6000, 0)).toBeNull();
    expect(nominalValue(6000, -1)).toBeNull();
    expect(nominalValue(Number.NaN, 1000)).toBeNull();
  });

  it('does not price a holding without a currency', () => {
    expect(holdingNominal({ nominalAmount: 5, currency: null, denomination: 100 })).toBeNull();
    expect(holdingNominal({ nominalAmount: 5, currency: 'EUR', denomination: 100 })).toBe(500);
  });

  it('totals per currency and counts what cannot be priced instead of adding units', () => {
    const { totals, unpriced } = nominalTotals([
      { nominalAmount: 10, currency: 'EUR', denomination: 1000 },
      { nominalAmount: 5, currency: 'EUR', denomination: 100 },
      { nominalAmount: 2, currency: 'USD', denomination: 50 },
      { nominalAmount: 99999, currency: 'EUR', denomination: null },
    ]);
    expect(totals).toEqual([
      { currency: 'EUR', total: 10_500 },
      { currency: 'USD', total: 100 },
    ]);
    expect(unpriced).toBe(1);
  });
});
