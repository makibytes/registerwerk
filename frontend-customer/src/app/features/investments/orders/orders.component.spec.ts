import { beforeEach, describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { ChangeDetectorRef } from '@angular/core';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of, throwError } from 'rxjs';
import { OrdersComponent } from './orders.component';
import { SubscriptionOrderService } from '../../../core/api/subscription-order.service';
import { Offering } from '../../../core/models';

function offering(assetId: string, wallets: string[]): Offering {
  return {
    assetId, assetNumber: 'A-' + assetId, name: 'Bond ' + assetId, isin: null, tokenStandard: 'ERC3643',
    status: 'ISSUED', issuerName: 'Issuer', minInvestment: null, wallets,
  };
}

describe('OrdersComponent offerings', () => {
  const api = { myOfferings: vi.fn(), myOrders: vi.fn(), submit: vi.fn() };
  let component: OrdersComponent;

  beforeEach(() => {
    vi.resetAllMocks();
    api.myOrders.mockReturnValue(of([]));
    api.myOfferings.mockReturnValue(of([offering('1', ['0xaa']), offering('2', ['0xaa', '0xbb']), offering('3', [])]));
    api.submit.mockReturnValue(of({}));
    TestBed.configureTestingModule({
      providers: [
        { provide: SubscriptionOrderService, useValue: api },
        { provide: ChangeDetectorRef, useValue: { markForCheck: () => undefined } },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
      ],
    });
    component = TestBed.runInInjectionContext(() => new OrdersComponent());
    component.ngOnInit();
  });

  function choose(assetId: string): void {
    component.form.assetId = assetId;
    component.offeringChanged();
  }

  it('preselects the only wallet and never keeps one the offering does not allow', () => {
    choose('1');
    expect(component.form.walletAddress).toBe('0xaa');

    choose('2');
    expect(component.form.walletAddress).toBe('0xaa');

    choose('3');
    expect(component.form.walletAddress).toBe('');
  });

  it('cannot submit without an offering, a wallet and a positive amount', () => {
    component.form.requestedAmount = 10;
    expect(component.canSubmit).toBe(false);

    choose('3');
    expect(component.canSubmit).toBe(false);

    choose('1');
    component.submitOrder();
    expect(api.submit).toHaveBeenCalledWith('1', '0xaa', 10);
  });

  it('says so when the offerings cannot be loaded', () => {
    api.myOfferings.mockReturnValue(throwError(() => new Error('down')));
    component.loadOfferings();
    expect(component.offeringsError).toBe(true);
    expect(component.offeringsLoading).toBe(false);
  });
});
