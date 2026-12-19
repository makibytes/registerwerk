import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ApprovalQueueService } from '../../../core/api/approval-queue.service';
import { IssuanceService } from '../../../core/api/issuance.service';
import { SubscriptionOrderService } from '../../../core/api/subscription-order.service';
import { SubscriptionOrder } from '../../../core/models';
import { IssuerOrdersComponent } from './issuer-orders.component';

function order(over: Partial<SubscriptionOrder>): SubscriptionOrder {
    return {
        id: 'o1', assetId: 'a1', investorEntityId: 'e1', walletAddress: '0x7099000000000000000000000000000000000001',
        requestedAmount: 6000, allocatedAmount: null, status: 'SUBMITTED', submittedAt: '2026-12-01T10:00:00Z',
        allocatedAt: null, allocatedBy: null, confirmedAt: null, resultingHolderId: null, rejectionReason: null,
        acceptedAt: null, allocationExpiresAt: null, amountDue: null, paymentCurrency: null, paidAmount: null,
        refundDue: null, paymentReference: null, paymentConfirmedAt: null, settledAt: null, lapsedAt: null,
        releaseReason: null, investorName: 'Nirgendbank Invest AG', ...over,
    };
}

function setup(orders: SubscriptionOrder[]) {
    const service = {
        listForAsset: vi.fn(() => of({ content: orders, totalElements: orders.length, totalPages: 1, page: 0, size: 100 })),
        allocate: vi.fn(() => of(order({ status: 'ALLOCATED' }))),
        confirmPayment: vi.fn(),
        release: vi.fn(),
        reject: vi.fn(),
        settle: vi.fn(),
    };
    TestBed.configureTestingModule({
        providers: [
            { provide: SubscriptionOrderService, useValue: service },
            { provide: IssuanceService, useValue: { stepUp: vi.fn(() => of({ stepUpToken: 'su' })) } },
            { provide: ApprovalQueueService, useValue: {} },
        ],
    });
    const fixture = TestBed.createComponent(IssuerOrdersComponent);
    fixture.componentRef.setInput('assetId', 'a1');
    fixture.componentRef.setInput('unitValue', 1);
    fixture.componentRef.setInput('unitCurrency', 'EUR');
    fixture.detectChanges();
    return { fixture, service, host: fixture.nativeElement as HTMLElement, component: fixture.componentInstance };
}

describe('IssuerOrdersComponent', () => {
    it('lists the investor by name with the action that fits the order status', () => {
        const { host } = setup([
            order({ id: 'o1', status: 'SUBMITTED' }),
            order({ id: 'o2', status: 'ALLOCATED', allocatedAmount: 6000, acceptedAt: '2026-12-01T11:00:00Z', amountDue: 6000, paymentCurrency: 'EUR' }),
            order({ id: 'o3', status: 'ALLOCATED', allocatedAmount: 4000 }),
            order({ id: 'o4', status: 'PAYMENT_CONFIRMED', allocatedAmount: 6000, acceptedAt: '2026-12-01T11:00:00Z' }),
        ]);
        const rows = Array.from(host.querySelectorAll('tbody tr'), (r) => r.textContent?.replace(/\s+/g, ' ') ?? '');
        expect(rows).toHaveLength(4);
        expect(rows[0]).toContain('Nirgendbank Invest AG');
        expect(rows[0]).toContain('Allocate');
        expect(rows[1]).toContain('Confirm payment');
        expect(rows[2]).toContain('Waiting for the investor to accept');
        expect(rows[2]).not.toContain('Confirm payment');
        expect(rows[3]).toContain('Settle');
    });

    it('allocates whole units only, and not more than requested', () => {
        const { component, service } = setup([order({})]);
        component.open('allocate', component.orders[0]);

        component.units = 2.5;
        expect(component.canSubmit()).toBe(false);
        component.units = 6001;
        expect(component.canSubmit()).toBe(false);
        component.units = 4000;
        expect(component.canSubmit()).toBe(true);

        component.submit();
        expect(service.allocate).toHaveBeenCalledWith('o1', 4000);
    });

    it('files exactly the settle call for approval and cannot settle before it is approved', () => {
        const { component } = setup([order({ status: 'PAYMENT_CONFIRMED', allocatedAmount: 6000, acceptedAt: '2026-12-01T11:00:00Z' })]);
        component.open('settle', component.orders[0]);

        expect(component.settleRequest()).toEqual({
            action: 'SUBSCRIPTION_SETTLE', method: 'POST', path: '/api/v1/orders/o1/settle', body: {},
        });
        expect(component.settleRequest()).toBe(component.settleRequest()); // stable identity for the box's input
        expect(component.canSubmit()).toBe(false);
    });

    it('payment needs a positive amount and a reference', () => {
        const { component } = setup([order({ status: 'ALLOCATED', allocatedAmount: 6000, acceptedAt: '2026-12-01T11:00:00Z', amountDue: 6000 })]);
        component.open('payment', component.orders[0]);
        expect(component.paidAmount).toBe(6000);
        expect(component.canSubmit()).toBe(false);
        component.paymentReference = 'PAY-1';
        expect(component.canSubmit()).toBe(true);
    });
});
