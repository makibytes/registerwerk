import { describe, expect, it } from 'vitest';
import type { TradeDvp } from '../../core/models';
import { dvpActions } from './trade-dvp-dialog.component';

const base = { chainState: 'NONE', expired: false, refusal: null, problem: null } as const;
const buyer = (over: Partial<TradeDvp> = {}) => ({ ...base, side: 'BUY', ...over }) as TradeDvp;
const seller = (over: Partial<TradeDvp> = {}) => ({ ...base, side: 'SELL', ...over }) as TradeDvp;
const pending = { settlementStatus: 'PENDING' } as const;
const locked = { settlementStatus: 'PAYMENT_LOCKED' } as const;

describe('what each party may sign', () => {
  it('lets the buyer pay in while the trade is open and nothing is in the contract', () => {
    expect(dvpActions(pending, buyer())).toEqual({ payIn: true, deliver: false, returnPayment: false });
  });

  it('offers no payment for a cancelled trade, after the deadline, or when a check refuses it', () => {
    expect(dvpActions({ settlementStatus: 'CANCELLED' }, buyer()).payIn).toBe(false);
    expect(dvpActions(pending, buyer({ expired: true })).payIn).toBe(false);
    expect(dvpActions(pending, buyer({ refusal: 'not eligible' })).payIn).toBe(false);
  });

  it('lets the seller deliver only once the register has seen the agreed payment', () => {
    expect(dvpActions(pending, seller({ chainState: 'LOCKED' })).deliver).toBe(false);
    expect(dvpActions(locked, seller({ chainState: 'LOCKED' })).deliver).toBe(true);
    expect(dvpActions(locked, seller({ chainState: 'LOCKED', problem: 'other terms' })).deliver).toBe(false);
  });

  it('never holds back money that goes back to the buyer', () => {
    expect(dvpActions(locked, seller({ chainState: 'LOCKED', refusal: 'frozen' })).returnPayment).toBe(true);
    expect(dvpActions(locked, buyer({ chainState: 'LOCKED' })).returnPayment).toBe(false);
    expect(dvpActions({ settlementStatus: 'CANCELLED' }, buyer({ chainState: 'LOCKED', expired: true })).returnPayment)
      .toBe(true);
  });
});
