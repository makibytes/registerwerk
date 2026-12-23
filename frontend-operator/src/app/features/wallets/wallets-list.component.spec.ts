import { describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { OperatorWallet } from '../../core/models';
import { stepUpDialogSpy, TOKENS } from '../../shared/components/step-up/step-up-test-helper';
import { WalletsListComponent } from './wallets-list.component';

describe('WalletsListComponent - keystore export', () => {
  it('asks for both proofs before it sends the password', () => {
    // The export dialog answers with the password; the step-up dialog with both tokens.
    const spy = stepUpDialogSpy({ password: 'pw' });
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatDialog, useValue: spy.dialog },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new WalletsListComponent());

    component.exportKeystore({ id: 'w1', name: 'Operator' } as OperatorWallet);

    expect(spy.stepUps[0]).toMatchObject({
      requireDualControl: true, action: 'WALLET_KEYSTORE_EXPORT',
      target: 'POST /api/v1/admin/wallets/w1/export-keystore',
    });
    // The password is never shown to the second approver: this request's body is not part of the approval.
    expect(spy.stepUps[0].targetBody).toBeUndefined();
    const request = TestBed.inject(HttpTestingController)
      .expectOne((r) => r.url.endsWith('/admin/wallets/w1/export-keystore'));
    expect(request.request.body).toEqual({ password: 'pw' });
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${TOKENS.stepUpToken}`);
    expect(request.request.headers.get('X-Dual-Control-Token')).toBe(TOKENS.dualControlToken);
  });
});
