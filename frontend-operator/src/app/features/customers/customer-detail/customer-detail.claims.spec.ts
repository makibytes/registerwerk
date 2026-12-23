import { afterEach, describe, expect, it, vi } from 'vitest';
import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { AuthService } from '../../../core/auth/auth.service';
import { stepUpDialogSpy, TOKENS } from '../../../shared/components/step-up/step-up-test-helper';
import { CustomerDetailComponent } from './customer-detail.component';

describe('CustomerDetailComponent - on-chain claims', () => {
  afterEach(() => vi.restoreAllMocks());

  function setup() {
    const spy = stepUpDialogSpy();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: MatDialog, useValue: spy.dialog },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
        { provide: AuthService, useValue: { hasRole: () => true } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new CustomerDetailComponent());
    component.id = 'e1';
    return { component, spy, http: TestBed.inject(HttpTestingController) };
  }

  const identity = (id: string) => ({ id, syncStatus: 'READY' }) as never;

  for (const kind of ['kyc', 'aml'] as const) {
    it(`sends both proofs with the ${kind.toUpperCase()} claim, bound to the body it sends`, () => {
      const { component, spy, http } = setup();

      if (kind === 'kyc') component.issueKycClaim(identity('i1'));
      else component.issueAmlClaim(identity('i1'));

      const path = `/entities/e1/onchain-identity/i1/claims/${kind}`;
      const request = http.expectOne((r) => r.url.endsWith(path));
      expect(spy.stepUps[0]).toMatchObject({
        requireDualControl: true, action: 'CLAIM_ISSUANCE', target: `POST /api/v1${path}`,
      });
      expect(spy.stepUps[0].targetBody).toEqual(request.request.body);
      expect(request.request.headers.get('Authorization')).toBe(`Bearer ${TOKENS.stepUpToken}`);
      expect(request.request.headers.get('X-Dual-Control-Token')).toBe(TOKENS.dualControlToken);
    });
  }

  it('asks for one claim approval at a time after a KYC approval', () => {
    const { component, spy, http } = setup();
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    component.identities = [identity('i1'), identity('i2')];

    component.approveKyc();
    http.expectOne((r) => r.url.endsWith('/entities/e1/kyc/approve')).flush({});

    expect(spy.stepUps.map((s) => s.action)).toEqual(['KYC_APPROVE', 'CLAIM_ISSUANCE']);
    http.expectOne((r) => r.url.endsWith('/onchain-identity/i1/claims/kyc')).flush({});
    expect(spy.stepUps).toHaveLength(3);
    http.expectOne((r) => r.url.endsWith('/onchain-identity/i2/claims/kyc'));
  });
});
