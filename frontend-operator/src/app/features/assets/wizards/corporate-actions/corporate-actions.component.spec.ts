import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatDialog } from '@angular/material/dialog';
import { of } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { CorporateActionsComponent } from './corporate-actions.component';

describe('CorporateActionsComponent held payouts', () => {
  afterEach(() => vi.unstubAllGlobals());

  const held = {
    entryId: 'entry-1', corporateActionId: 'ca-1', actionType: 'COUPON', investorId: 'entity-1',
    investorName: 'Nirgendbank Invest AG', walletAddress: '0xinvestor', amount: 45, currency: 'EUR',
    heldReason: 'the entity has no approved KYC', stillBlockedBy: [] as string[],
  };

  function render(rows: unknown[], open = vi.fn()) {
    TestBed.configureTestingModule({
      imports: [CorporateActionsComponent],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.overrideProvider(MatDialog, { useValue: { open } });
    const fixture = TestBed.createComponent(CorporateActionsComponent);
    fixture.componentInstance.assetId = 'a1';
    fixture.detectChanges();
    const http = TestBed.inject(HttpTestingController);
    http.expectOne((r) => r.url.endsWith('/corporate-actions/held-entitlements')).flush(rows);
    http.expectOne((r) => r.url.endsWith('/corporate-actions')).flush([]);
    fixture.detectChanges();
    const button = () => Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button'))
      .find((b) => b.textContent?.includes('Record payment'));
    return { fixture, http, button, text: () => (fixture.nativeElement as HTMLElement).textContent ?? '' };
  }

  it('shows nothing when no payout is held', () => {
    const { text } = render([]);
    expect(text()).not.toContain('Held payouts');
  });

  it('does not offer the payment while the holder is still blocked, and says why', () => {
    const { text, button } = render([{ ...held, stillBlockedBy: ['has an active Sperrvermerk'] }]);
    expect(text()).toContain('Still blocked: the entity has an active Sperrvermerk');
    expect(button()?.disabled).toBe(true);
  });

  it('records the payment with a second approver bound to the entry and the reference', () => {
    vi.stubGlobal('prompt', vi.fn().mockReturnValue('SEPA-1'));
    const open = vi.fn().mockReturnValue({ afterClosed: () => of({ stepUpToken: 'mine', dualControlToken: 'theirs' }) });
    const { http, button } = render([held], open);

    button()!.click();

    expect(open.mock.calls[0][1].data).toMatchObject({
      requireDualControl: true,
      action: 'CORPORATE_ACTION_HELD_PAYOUT',
      target: 'POST /api/v1/corporate-actions/ca-1/held-entitlements/entry-1/pay',
      targetBody: { reference: 'SEPA-1' },
    });
    const request = http.expectOne((r) => r.url.endsWith('/corporate-actions/ca-1/held-entitlements/entry-1/pay'));
    expect(request.request.body).toEqual({ reference: 'SEPA-1' });
    expect(request.request.headers.get('Authorization')).toBe('Bearer mine');
    expect(request.request.headers.get('X-Dual-Control-Token')).toBe('theirs');
  });
});

describe('CorporateActionsComponent partial redemption', () => {
  const terms = {
    assetId: 'a1', faceValue: 1000, outstandingNominal: 750, currencyIso: 'EUR', bondStatus: 'ACTIVE',
    maturityDate: '2028-06-30',
  };
  const row = (paymentDate: string, couponStatus = 'SCHEDULED') => ({ paymentDate, periodEnd: paymentDate, couponStatus });

  function render(bondTerms: unknown, open = vi.fn()) {
    TestBed.configureTestingModule({
      imports: [CorporateActionsComponent],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.overrideProvider(MatDialog, { useValue: { open } });
    const fixture = TestBed.createComponent(CorporateActionsComponent);
    fixture.componentInstance.assetId = 'a1';
    fixture.detectChanges();
    const http = TestBed.inject(HttpTestingController);
    http.expectOne((r) => r.url.endsWith('/corporate-actions/held-entitlements')).flush([]);
    http.expectOne((r) => r.url.endsWith('/corporate-actions')).flush([]);
    http.expectOne((r) => r.url.endsWith('/assets/a1/bond-terms')).flush(bondTerms as object | null);
    const button = () => Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button'))
      .find((b) => b.textContent?.includes('Partial redemption'));
    return { fixture, http, button };
  }

  it('is not offered for an asset without bond terms', () => {
    const { fixture, button } = render(null);
    fixture.detectChanges();
    expect(button()).toBeUndefined();
  });

  it('offers the coupon dates before maturity and files the proposal with the step-up token', () => {
    const open = vi.fn()
      .mockReturnValueOnce({ afterClosed: () => of({ paymentDate: '2027-06-30', amountPerUnit: 250 }) })
      .mockReturnValueOnce({ afterClosed: () => of({ stepUpToken: 'mine' }) });
    const { fixture, http, button } = render(terms, open);
    http.expectOne((r) => r.url.endsWith('/assets/a1/bond-terms/schedule')).flush([
      row('2026-06-30', 'PAID'), row('2027-06-30'), row('2028-06-30'),
    ]);
    fixture.detectChanges();

    button()!.click();

    expect(open.mock.calls[0][1].data).toEqual({ outstandingNominal: 750, currency: 'EUR', paymentDates: ['2027-06-30'] });
    expect(open.mock.calls[1][1].data).toMatchObject({ action: 'CORPORATE_ACTION_PARTIAL_REDEMPTION' });
    const request = http.expectOne((r) => r.url.endsWith('/corporate-actions/partial-redemptions'));
    expect(request.request.body).toEqual({ assetId: 'a1', paymentDate: '2027-06-30', amountPerUnit: 250 });
    expect(request.request.headers.get('Authorization')).toBe('Bearer mine');
  });
});
