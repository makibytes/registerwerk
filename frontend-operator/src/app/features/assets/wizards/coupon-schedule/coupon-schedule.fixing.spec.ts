import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatDialog } from '@angular/material/dialog';
import { of } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { CouponScheduleComponent } from './coupon-schedule.component';

describe('CouponScheduleComponent rate fixing', () => {
  afterEach(() => vi.unstubAllGlobals());

  const row = {
    id: 'coupon-1', periodNo: 1, periodStart: '2020-01-02', periodEnd: '2020-07-02', announcementDate: null,
    recordDate: null, paymentDate: '2020-07-02', dayCountFraction: 0.5, amountPerUnit: null, couponStatus: 'SCHEDULED',
    paidDate: null, scheduleVersion: 1,
  };

  function render(rows: unknown[], open = vi.fn()) {
    TestBed.configureTestingModule({
      imports: [CouponScheduleComponent],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.overrideProvider(MatDialog, { useValue: { open } });
    const fixture = TestBed.createComponent(CouponScheduleComponent);
    fixture.componentRef.setInput('assetId', 'a1');
    fixture.detectChanges();
    const http = TestBed.inject(HttpTestingController);
    http.expectOne((r) => r.url.endsWith('/assets/a1/bond-terms/schedule')).flush(rows);
    fixture.detectChanges();
    const element = fixture.nativeElement as HTMLElement;
    const button = () => Array.from(element.querySelectorAll('button')).find((b) => b.textContent?.includes('Record rate'));
    return { http, button, text: () => element.textContent ?? '' };
  }

  it('offers nothing on a fixed-rate schedule', () => {
    const { text, button } = render([{ ...row, amountPerUnit: 20 }]);
    expect(text()).not.toContain('Rate fixing');
    expect(button()).toBeUndefined();
  });

  it('does not offer the rate before its fixing date', () => {
    const { text, button } = render([{ ...row, fixingDate: '2999-01-01' }]);
    expect(text()).toContain('Rate fixing');
    expect(button()).toBeUndefined();
  });

  it('sends the rate as a fraction with a second approver bound to it', () => {
    vi.stubGlobal('prompt', vi.fn().mockReturnValue('2,9'));
    const open = vi.fn().mockReturnValue({ afterClosed: () => of({ stepUpToken: 'mine', dualControlToken: 'theirs' }) });
    const { http, button } = render([{ ...row, fixingDate: '2019-12-31' }], open);

    button()!.click();

    expect(open.mock.calls[0][1].data).toMatchObject({
      requireDualControl: true,
      action: 'COUPON_RATE_FIXING',
      target: 'POST /api/v1/assets/a1/bond-terms/schedule/coupon-1/fixing',
      targetBody: { referenceRate: 0.029 },
    });
    const request = http.expectOne((r) => r.url.endsWith('/bond-terms/schedule/coupon-1/fixing'));
    expect(request.request.body).toEqual({ referenceRate: 0.029 });
    expect(request.request.headers.get('X-Dual-Control-Token')).toBe('theirs');
  });
});
