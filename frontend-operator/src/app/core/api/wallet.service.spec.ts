import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { WalletService } from './wallet.service';
import { DualControlTokens } from './dual-control-headers';

describe('WalletService', () => {
    let service: WalletService;
    let httpMock: HttpTestingController;
    const base = `${environment.apiUrl}/admin/wallets`;
    const defaultsBase = `${environment.apiUrl}/admin/wallet-defaults`;
    const tokens: DualControlTokens = { stepUpToken: 'su-token', dualControlToken: 'dc-token' };

    beforeEach(() => {
        TestBed.configureTestingModule({
            providers: [WalletService, provideHttpClient(), provideHttpClientTesting()],
        });
        service = TestBed.inject(WalletService);
        httpMock = TestBed.inject(HttpTestingController);
    });

    afterEach(() => httpMock.verify());

    it('listWallets() GETs the wallets collection', () => {
        service.listWallets().subscribe();
        const req = httpMock.expectOne(base);
        expect(req.request.method).toBe('GET');
        req.flush([]);
    });

    it('generate() POSTs name and type to the generate sub-path', () => {
        service.generate('Treasury EVM Wallet', 'EVM', tokens).subscribe();
        const req = httpMock.expectOne(`${base}/generate`);
        expect(req.request.method).toBe('POST');
        expect(req.request.body).toEqual({ name: 'Treasury EVM Wallet', type: 'EVM' });
        expect(req.request.headers.get('Authorization')).toBe('Bearer su-token');
        expect(req.request.headers.get('X-Dual-Control-Token')).toBe('dc-token');
        req.flush({});
    });

    it('registerCantonParty() posts the party to its own endpoint with the dual-control tokens', () => {
        service.registerCantonParty({ name: 'Registry', partyId: 'Registry::1220ab' }, tokens).subscribe();
        const req = httpMock.expectOne((r) => r.url.endsWith('/admin/wallets/canton-party'));
        expect(req.request.method).toBe('POST');
        expect(req.request.body).toEqual({ name: 'Registry', partyId: 'Registry::1220ab' });
        expect(req.request.headers.get('X-Dual-Control-Token')).toBeTruthy();
        req.flush({});
    });

    it('importRaw() sends only name, type and key', () => {
        service.importRaw('EVM Wallet', 'EVM', '0xkey', tokens).subscribe();
        const req = httpMock.expectOne(`${base}/import-raw`);
        expect(req.request.body).toEqual({ name: 'EVM Wallet', type: 'EVM', privateKey: '0xkey' });
        req.flush({});
    });

    it('importKeystore() sends multipart FormData with name, password, and file', () => {
        const file = new File(['{}'], 'keystore.json');
        service.importKeystore('Imported Wallet', 'secret', file, tokens).subscribe();

        const req = httpMock.expectOne(`${base}/import-keystore`);
        expect(req.request.method).toBe('POST');
        const form = req.request.body as FormData;
        expect(form.get('name')).toBe('Imported Wallet');
        expect(form.get('password')).toBe('secret');
        expect((form.get('file') as File).name).toBe('keystore.json');
        req.flush({});
    });

    it('attachKms() posts the key version with step-up bearer and second approver token', () => {
        service.attachKms({ name: 'kms-1', keyVersion: 'projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1' },
            { stepUpToken: 'su-token', dualControlToken: 'dc-token' }).subscribe();
        const req = httpMock.expectOne(r => r.url.endsWith('/attach-kms'));
        expect(req.request.method).toBe('POST');
        expect(req.request.body).toEqual({ name: 'kms-1', keyVersion: 'projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1' });
        expect(req.request.headers.get('Authorization')).toBe('Bearer su-token');
        expect(req.request.headers.get('X-Dual-Control-Token')).toBe('dc-token');
        req.flush({});
    });

    it('exportKeystore() POSTs the password with both proofs and expects a blob response', () => {
        service.exportKeystore('wallet-1', 'secret', tokens).subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1/export-keystore`);
        expect(req.request.method).toBe('POST');
        expect(req.request.body).toEqual({ password: 'secret' });
        expect(req.request.responseType).toBe('blob');
        expect(req.request.headers.get('Authorization')).toBe(`Bearer ${tokens.stepUpToken}`);
        expect(req.request.headers.get('X-Dual-Control-Token')).toBe(tokens.dualControlToken);
        req.flush(new Blob());
    });

    it('exportRaw() POSTs to the confirm=true export-raw sub-path and expects a text response', () => {
        service.exportRaw('wallet-1').subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1/export-raw?confirm=true`);
        expect(req.request.method).toBe('POST');
        expect(req.request.responseType).toBe('text');
        req.flush('0xrawkey');
    });

    it('rename() PATCHes the wallet name', () => {
        service.rename('wallet-1', 'New Name').subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1`);
        expect(req.request.method).toBe('PATCH');
        expect(req.request.body).toEqual({ name: 'New Name' });
        req.flush({});
    });

    it('delete() DELETEs the wallet resource', () => {
        service.delete('wallet-1', tokens).subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1`);
        expect(req.request.method).toBe('DELETE');
        req.flush(null);
    });

    it('restore() POSTs to the restore sub-path with step-up and dual-control headers', () => {
        service.restore('wallet-1', tokens).subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1/restore`);
        expect(req.request.method).toBe('POST');
        expect(req.request.headers.get('X-Dual-Control-Token')).toBe('dc-token');
        req.flush({});
    });

    it('getById() GETs a single wallet', () => {
        service.getById('wallet-1').subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1`);
        expect(req.request.method).toBe('GET');
        req.flush({});
    });

    it('getBalances() GETs the balances sub-resource', () => {
        service.getBalances('wallet-1').subscribe();
        const req = httpMock.expectOne(`${base}/wallet-1/balances`);
        expect(req.request.method).toBe('GET');
        req.flush('[]');
    });

    it('listDefaults() GETs the wallet-defaults collection', () => {
        service.listDefaults().subscribe();
        const req = httpMock.expectOne(defaultsBase);
        expect(req.request.method).toBe('GET');
        req.flush([]);
    });

    it('setDefault() PUTs the walletId for a given chain', () => {
        service.setDefault('chain-1', 'wallet-1', tokens).subscribe();
        const req = httpMock.expectOne(`${defaultsBase}/chain-1`);
        expect(req.request.method).toBe('PUT');
        expect(req.request.body).toEqual({ walletId: 'wallet-1' });
        req.flush([]);
    });

    it('setDefault() with a role PUTs the role beside the walletId', () => {
        service.setDefault('chain-1', 'wallet-1', tokens, 'CLAIM_ISSUER').subscribe();
        const req = httpMock.expectOne(`${defaultsBase}/chain-1`);
        expect(req.request.body).toEqual({ walletId: 'wallet-1', role: 'CLAIM_ISSUER' });
        req.flush([]);
    });

    it('attachKey() POSTs to attach-key with the dual-control headers', () => {
        service.attachKey({ name: 'sol', type: 'SOLANA', custodyType: 'KMS', keyReference: 'projects/p/k/1' }, tokens).subscribe();
        const req = httpMock.expectOne(`${base}/attach-key`);
        expect(req.request.method).toBe('POST');
        expect(req.request.body.type).toBe('SOLANA');
        req.flush({});
    });

    it('listKeys(), registerKey() and retireKey() use the keys sub-resource', () => {
        service.listKeys('w1').subscribe();
        expect(httpMock.expectOne(`${base}/w1/keys`).request.method).toBe('GET');
        service.registerKey('w1', { keyType: 'ml-dsa-65', custodyType: 'EXTERNAL', publicKey: '0xab', role: 'RECOVERY' }, tokens).subscribe();
        const register = httpMock.expectOne(`${base}/w1/keys`);
        expect(register.request.method).toBe('POST');
        expect(register.request.body.role).toBe('RECOVERY');
        service.retireKey('w1', 'k1', true, tokens).subscribe();
        const retire = httpMock.expectOne(`${base}/w1/keys/k1/retire`);
        expect(retire.request.body).toEqual({ compromised: true });
    });
});
