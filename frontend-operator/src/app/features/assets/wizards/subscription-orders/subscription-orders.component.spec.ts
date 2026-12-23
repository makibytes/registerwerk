import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';
import { SubscriptionOrder } from '../../../../core/models';
import { SubscriptionOrdersComponent } from './subscription-orders.component';

describe('SubscriptionOrdersComponent settlement', () => {
  const order = { id: 'order-1', status: 'PAYMENT_CONFIRMED' } as SubscriptionOrder;

  function setup(dialogResult: unknown) {
    const open = vi.fn().mockReturnValue({ afterClosed: () => of(dialogResult) });
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatDialog, useValue: { open, closeAll: vi.fn() } },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new SubscriptionOrdersComponent());
    return { component, open, http: TestBed.inject(HttpTestingController) };
  }

  it('names the investor in the list, and falls back to the ID', () => {
    TestBed.configureTestingModule({
      imports: [SubscriptionOrdersComponent],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const fixture = TestBed.createComponent(SubscriptionOrdersComponent);
    fixture.componentInstance.assetId = 'a1';
    fixture.detectChanges();
    const row = { status: 'SUBMITTED', requestedAmount: 1, allocatedAmount: null, amountDue: null, walletAddress: '0x1' };
    TestBed.inject(HttpTestingController).expectOne((r) => r.url.endsWith('/assets/a1/orders')).flush({
      content: [
        { ...row, id: 'o1', investorEntityId: 'entity-1', investorName: 'Nirgendbank Invest AG' },
        { ...row, id: 'o2', investorEntityId: 'entity-2', investorName: null },
      ],
      totalElements: 2, totalPages: 1, number: 0, size: 200,
    });
    fixture.detectChanges();

    const text = (fixture.nativeElement as HTMLElement).textContent;
    expect(text).toContain('Nirgendbank Invest AG');
    expect(text).not.toContain('entity-1');
    expect(text).toContain('entity-2');
  });

  it('registers the investor first: prefilled, with a second approver, then the call', () => {
    const open = vi.fn()
      .mockReturnValueOnce({ afterClosed: () => of({
        walletAddress: '0xinvestor', legalEntityId: 'entity-9', chainConfigId: 'chain-1', countryCode: 276 }) })
      .mockReturnValueOnce({ afterClosed: () => of({ stepUpToken: 'mine', dualControlToken: 'theirs' }) });
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatDialog, useValue: { open, closeAll: vi.fn() } },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new SubscriptionOrdersComponent());
    component.assetId = 'asset-7';

    component.registerInvestor({
      ...order, walletAddress: '0xinvestor', investorEntityId: 'entity-9', investorName: 'Nirgendbank Invest AG',
      identityRegistration: { deploymentId: 'dep-3', chainConfigId: 'chain-1' },
    });

    expect(open.mock.calls[0][1].data).toEqual({
      walletAddress: '0xinvestor', legalEntityId: 'entity-9', chainConfigId: 'chain-1' });
    expect(open.mock.calls[1][1].data).toMatchObject({
      requireDualControl: true,
      action: 'IDENTITY_REGISTRATION',
      target: 'POST /api/v1/assets/asset-7/erc3643/dep-3/identity-registry',
    });
    const request = TestBed.inject(HttpTestingController)
      .expectOne((r) => r.url.endsWith('/assets/asset-7/erc3643/dep-3/identity-registry'));
    expect(request.request.headers.get('X-Dual-Control-Token')).toBe('theirs');
    expect(request.request.body.countryCode).toBe(276);
  });

  it('asks for a second approver, bound to this order, because settling admits the wallet to the token', () => {
    const { component, open } = setup(undefined);

    component.settle(order);

    expect(open.mock.calls[0][1].data).toMatchObject({
      requireDualControl: true,
      action: 'SUBSCRIPTION_SETTLE',
      target: 'POST /api/v1/orders/order-1/settle',
      targetBody: {},
    });
  });

  it('sends the step-up token and the second approval with the settlement', () => {
    const { component, http } = setup({ stepUpToken: 'mine', dualControlToken: 'theirs' });

    component.settle(order);

    const request = http.expectOne((r) => r.url.endsWith('/orders/order-1/settle'));
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({});
    expect(request.request.headers.get('Authorization')).toBe('Bearer mine');
    expect(request.request.headers.get('X-Dual-Control-Token')).toBe('theirs');
  });

  it('leaves the second-approval header out when none was needed (fewer than two enrolled admins)', () => {
    const { component, http } = setup({ stepUpToken: 'mine' });

    component.settle(order);

    const request = http.expectOne((r) => r.url.endsWith('/orders/order-1/settle'));
    expect(request.request.headers.has('X-Dual-Control-Token')).toBe(false);
  });

  it('settles nothing when the dialog is cancelled', () => {
    const { component, http } = setup(undefined);

    component.settle(order);

    http.expectNone((r) => r.url.endsWith('/orders/order-1/settle'));
  });
});
