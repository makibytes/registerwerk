import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { SubscriptionOrderService } from './subscription-order.service';
import { IssuanceService } from './issuance.service';
import { environment } from '../../../environments/environment';

describe('SubscriptionOrderService (T3-08)', () => {
    let service: SubscriptionOrderService;
    let httpMock: HttpTestingController;
    const base = environment.apiUrl;

    beforeEach(() => {
        TestBed.configureTestingModule({
            providers: [SubscriptionOrderService, IssuanceService, provideHttpClient(), provideHttpClientTesting()],
        });
        service = TestBed.inject(SubscriptionOrderService);
        httpMock = TestBed.inject(HttpTestingController);
    });

    afterEach(() => httpMock.verify());

    it('accept() posts to /accept and no longer implies a register entry', () => {
        service.accept('order-1').subscribe();
        const req = httpMock.expectOne(`${base}/orders/order-1/accept`);
        expect(req.request.method).toBe('POST');
        req.flush({});
    });

    it('issuer register entries are requests, not direct writes (T3-13)', () => {
        TestBed.inject(IssuanceService).requestHolderEntry('asset-1', {
            investorId: 'inv-1', walletAddress: '0xabc', nominalAmount: 5,
            instructingParty: 'COURT', instructionReference: 'AZ 1',
        }).subscribe();
        const req = httpMock.expectOne(`${base}/assets/asset-1/holders/change-requests`);
        expect(req.request.method).toBe('POST');
        expect(req.request.body.requestType).toBe('ADD_HOLDER');
        expect(req.request.body.instructionReference).toBe('AZ 1');
        req.flush({});
    });

    it('issuer calls hit the order endpoints and carry the right credentials', () => {
        service.listForAsset('asset-1').subscribe();
        const list = httpMock.expectOne(r => r.url === `${base}/assets/asset-1/orders`);
        expect(list.request.params.get('size')).toBe('100');
        list.flush({ content: [], totalElements: 0, totalPages: 0, page: 0, size: 100 });

        service.allocate('o1', 40).subscribe();
        const allocate = httpMock.expectOne(`${base}/orders/o1/allocate`);
        expect(allocate.request.body).toEqual({ allocatedAmount: 40 });
        allocate.flush({});

        service.confirmPayment('o1', { paidAmount: 40, paymentReference: 'PAY-1' }, 'su-token').subscribe();
        const pay = httpMock.expectOne(`${base}/orders/o1/confirm-payment`);
        expect(pay.request.headers.get('Authorization')).toBe('Bearer su-token');
        pay.flush({});

        service.release('o1', 'investor withdrew').subscribe();
        const release = httpMock.expectOne(`${base}/orders/o1/release`);
        expect(release.request.headers.has('Authorization')).toBe(false);
        release.flush({});
    });

    it('settle() sends the claimed approval and the initiator\'s own step-up token with an empty body', () => {
        service.settle('o1', { approvalToken: 'dc-token', stepUpToken: 'su-token' }).subscribe();
        const req = httpMock.expectOne(`${base}/orders/o1/settle`);
        expect(req.request.method).toBe('POST');
        expect(req.request.body).toEqual({});
        expect(req.request.headers.get('X-Dual-Control-Token')).toBe('dc-token');
        expect(req.request.headers.get('Authorization')).toBe('Bearer su-token');
        req.flush({});
    });
});
