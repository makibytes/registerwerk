import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { ChainCryptoService } from './chain-crypto.service';
import { CryptoStatusService } from './crypto-status.service';

describe('ChainCryptoService', () => {
    let service: ChainCryptoService;
    let httpMock: HttpTestingController;
    const capabilities = `${environment.apiUrl}/admin/chain-capabilities`;
    const overrides = `${environment.apiUrl}/admin/crypto/algorithm-overrides`;

    beforeEach(() => {
        TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
        service = TestBed.inject(ChainCryptoService);
        httpMock = TestBed.inject(HttpTestingController);
    });

    afterEach(() => httpMock.verify());

    it('reads the capabilities and the break-glass windows', () => {
        service.capabilities().subscribe();
        service.overrides().subscribe();

        httpMock.expectOne(capabilities).flush([]);
        httpMock.expectOne(overrides).flush([]);
    });

    it('changes a capability with the step-up token as bearer', () => {
        const update = { status: 'DISABLED' as const, accountClassHash: null, note: 'vendor advisory' };
        service.updateCapability('c-1', update, 'su').subscribe();

        const req = httpMock.expectOne(`${capabilities}/c-1`);
        expect(req.request.method).toBe('PUT');
        expect(req.request.body).toEqual(update);
        expect(req.request.headers.get('Authorization')).toBe('Bearer su');
        req.flush({});
    });

    it('opens a window with both tokens and closes it with the step-up token alone', () => {
        const grant = { algorithm: 'ecdsa-secp256k1', reason: 'freeze', minutes: 30 };
        service.openBreakGlass(grant, { stepUpToken: 'su', dualControlToken: 'dc' }).subscribe();
        const opened = httpMock.expectOne(overrides);
        expect(opened.request.method).toBe('POST');
        expect(opened.request.body).toEqual(grant);
        expect(opened.request.headers.get('X-Dual-Control-Token')).toBe('dc');
        opened.flush({});

        service.closeBreakGlass('w-1', 'su').subscribe();
        const closed = httpMock.expectOne(`${overrides}/w-1`);
        expect(closed.request.method).toBe('DELETE');
        expect(closed.request.headers.get('X-Dual-Control-Token')).toBeNull();
        closed.flush({});
    });

    it('asks for the crypto status at once, again on refresh, and keeps quiet when a request fails', async () => {
        const status = TestBed.inject(CryptoStatusService);
        const seen: string[] = [];
        const url = `${environment.apiUrl}/crypto/status`;
        const subscription = status.status$.subscribe(s => seen.push(s.level));

        await new Promise(resolve => setTimeout(resolve, 5));
        httpMock.expectOne(url).flush({
            level: 'OK', brokenAlgorithms: [], deprecatedAlgorithms: [], breakGlass: [], blockedChains: [],
        });
        status.refresh();
        httpMock.expectOne(url).flush('nope', { status: 500, statusText: 'Server Error' });
        status.refresh();
        httpMock.expectOne(url).flush({
            level: 'BROKEN', brokenAlgorithms: ['x'], deprecatedAlgorithms: [], breakGlass: [], blockedChains: [],
        });

        expect(seen).toEqual(['OK', 'BROKEN']);
        subscription.unsubscribe();
    });
});
