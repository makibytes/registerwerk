import { signal } from '@angular/core';
import type { Address } from 'viem';
import { describe, expect, it, vi } from 'vitest';
import type { TradeDvp } from '../models';
import { deliver, payIn, returnPayment } from './dvp.flow';

const SELLER = '0x90F79bf6EB2c4f870365E785982E1f101E93b906';
const BUYER = '0x70997970C51812dc3A010C7d01b50e0d17dc79C8';

const trade: TradeDvp = {
  executionId: 'e1', side: 'BUY', chainId: 11155111, chainName: 'Sepolia',
  settlementContract: '0x5fbdb2315678afecb367f032d93f642f64180aa3',
  clientRef: '0x' + '1'.repeat(64), tradeId: '0x' + '2'.repeat(64),
  sellerWallet: SELLER.toLowerCase(), buyerWallet: BUYER.toLowerCase(),
  assetToken: '0x' + 'a'.repeat(40), assetAmount: '50',
  paymentToken: '0x' + 'c'.repeat(40), paymentAmount: '5000000000', paymentDecimals: 6,
  currency: 'EUR', expiresAt: '2026-12-31T00:00:00Z', termsHash: '0x' + '3'.repeat(64),
  chainState: 'NONE', expired: false, problem: null, refusal: null,
};

function wallet(account: string) {
  return {
    address: signal<Address | null>(account as Address),
    connect: vi.fn(),
    ensureChain: vi.fn().mockResolvedValue(undefined),
    ensureAllowance: vi.fn().mockResolvedValue([]),
    writeContract: vi.fn().mockResolvedValue('0xhash'),
    waitForTransaction: vi.fn().mockResolvedValue({}),
  };
}

describe('delivery versus payment', () => {
  it('pays in exactly the agreed amount, with the agreed terms and deadline', async () => {
    const w = wallet(BUYER);

    await payIn(w, trade);

    expect(w.ensureChain).toHaveBeenCalledWith(11155111, 'Sepolia');
    expect(w.ensureAllowance).toHaveBeenCalledWith(trade.paymentToken, trade.settlementContract, 5_000_000_000n);
    expect(w.writeContract.mock.calls[0][0]).toMatchObject({
      address: trade.settlementContract,
      functionName: 'lockPayment',
      args: [trade.clientRef, trade.sellerWallet, trade.assetToken, 50n, trade.paymentToken, 5_000_000_000n,
        BigInt(Date.parse(trade.expiresAt) / 1000)],
    });
  });

  it('delivers against the agreed terms only', async () => {
    const w = wallet(SELLER);

    await deliver(w, { ...trade, side: 'SELL' });

    expect(w.ensureAllowance).toHaveBeenCalledWith(trade.assetToken, trade.settlementContract, 50n);
    expect(w.writeContract.mock.calls[0][0]).toMatchObject({ functionName: 'settle', args: [trade.tradeId, trade.termsHash] });
  });

  it('refuses to sign with another account than the one the trade was agreed for', async () => {
    const w = wallet(SELLER);

    await expect(payIn(w, trade)).rejects.toThrow('the trade was agreed for it');
    expect(w.ensureAllowance).not.toHaveBeenCalled();
    expect(w.writeContract).not.toHaveBeenCalled();
  });

  it('connects a wallet that is not connected yet, and returns the payment from the party\'s own account', async () => {
    const w = wallet(BUYER);
    w.address.set(null);
    w.connect.mockImplementation(async () => w.address.set(BUYER));

    await returnPayment(w, trade);

    expect(w.connect).toHaveBeenCalled();
    expect(w.writeContract.mock.calls[0][0]).toMatchObject({ functionName: 'cancel', args: [trade.tradeId] });
  });
});
