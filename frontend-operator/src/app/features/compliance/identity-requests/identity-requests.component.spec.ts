import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { ChangeDetectorRef } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { environment } from '../../../../environments/environment';
import { AuthService } from '../../../core/auth/auth.service';
import { IdentityRegistrationRequest } from '../../../core/api/identity-request.service';
import { IdentityRequestsComponent } from './identity-requests.component';

const REQUEST: IdentityRegistrationRequest = {
  id: 'q-1', entityId: 'e-1', entityName: 'Acme AG', assetId: 'a-1', assetName: 'Equity', assetNumber: 'A-1',
  deploymentId: 'd-1', chain: 'ETHEREUM', network: 'TESTNET', chainConfigId: 'c-1', walletAddress: '0xabc',
  note: null, status: 'OPEN', requestedAt: '2026-12-22T10:00:00Z', decidedAt: null, decisionReason: null,
};

describe('IdentityRequestsComponent', () => {
  let http: HttpTestingController;
  let component: IdentityRequestsComponent;
  const open = vi.fn();
  const queue = `${environment.apiUrl}/identity-registration-requests`;

  beforeEach(() => {
    open.mockReset();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatDialog, useValue: { open } },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
        { provide: AuthService, useValue: { hasRole: (role: string) => role === 'REGISTRY_ADMIN' } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    component = TestBed.runInInjectionContext(() => new IdentityRequestsComponent());
  });

  afterEach(() => http.verify());

  const flushQueue = () => http.expectOne(r => r.url === queue).flush({ content: [REQUEST], totalElements: 1 });

  it('registers the requested wallet with four eyes bound to exactly what is sent, then reloads', () => {
    const body = { walletAddress: '0xabc', legalEntityId: 'e-1', chainConfigId: 'c-1', countryCode: 276 };
    open.mockReturnValueOnce({ afterClosed: () => of(body) })
      .mockReturnValueOnce({ afterClosed: () => of({ stepUpToken: 's', dualControlToken: 'd' }) });

    component.register(REQUEST);

    expect(open.mock.calls[0][1].data).toEqual({ walletAddress: '0xabc', legalEntityId: 'e-1', chainConfigId: 'c-1' });
    expect(open.mock.calls[1][1].data).toMatchObject({
      action: 'IDENTITY_REGISTRATION',
      requireDualControl: true,
      target: 'POST /api/v1/assets/a-1/erc3643/d-1/identity-registry',
      targetBody: body,
    });
    const post = http.expectOne(`${environment.apiUrl}/assets/a-1/erc3643/d-1/identity-registry`);
    expect(post.request.body).toEqual(body);
    expect(post.request.headers.get('X-Dual-Control-Token')).toBe('d');
    post.flush({});
    flushQueue();
    expect(component.requests).toHaveLength(1);
  });

  it('rejects with the typed reason, and does nothing when the dialog is cancelled', () => {
    open.mockReturnValueOnce({ afterClosed: () => of(undefined) });
    component.reject(REQUEST);
    http.expectNone(`${queue}/q-1/reject`);

    open.mockReturnValueOnce({ afterClosed: () => of('KYC is not approved') });
    component.reject(REQUEST);
    const post = http.expectOne(`${queue}/q-1/reject`);
    expect(post.request.body).toEqual({ reason: 'KYC is not approved' });
    post.flush({});
    flushQueue();
  });
});
