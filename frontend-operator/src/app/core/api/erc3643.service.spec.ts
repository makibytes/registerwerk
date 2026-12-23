import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { Erc3643Service } from './erc3643.service';

describe('Erc3643Service identity registry', () => {
  let httpMock: HttpTestingController;
  const url = `${environment.apiUrl}/assets/a-1/erc3643/d-1/identity-registry`;
  const tokens = { stepUpToken: 'step', dualControlToken: 'second' };

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [Erc3643Service, provideHttpClient(), provideHttpClientTesting()],
    });
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  // Both routes require step-up and a second approver; without the headers the backend answers 403.
  it('registers a wallet with both tokens', () => {
    TestBed.inject(Erc3643Service).registerInvestor('a-1', 'd-1', {
      walletAddress: '0x1', legalEntityId: 'e-1', chainConfigId: 'c-1', countryCode: 276,
    }, tokens).subscribe();
    const req = httpMock.expectOne(url);
    expect(req.request.headers.get('Authorization')).toBe('Bearer step');
    expect(req.request.headers.get('X-Dual-Control-Token')).toBe('second');
    req.flush({});
  });

  it('removes a wallet with both tokens', () => {
    TestBed.inject(Erc3643Service).removeInvestor('a-1', 'd-1', 'r-1', tokens).subscribe();
    const req = httpMock.expectOne(`${url}/r-1`);
    expect(req.request.method).toBe('DELETE');
    expect(req.request.headers.get('Authorization')).toBe('Bearer step');
    expect(req.request.headers.get('X-Dual-Control-Token')).toBe('second');
    req.flush(null);
  });
});
