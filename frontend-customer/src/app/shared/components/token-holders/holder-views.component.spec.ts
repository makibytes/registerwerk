import { TestBed } from '@angular/core/testing';
import { HolderDistributionComponent } from './holder-distribution.component';
import { HolderTableComponent } from './holder-table.component';
import { LiveHolder } from './models';

/** The field names of the backend's `LiveHolderResponse`; a renamed field showed empty balances and 0 % shares. */
const fromBackend: LiveHolder[] = [
    { walletAddress: '0x1111111111111111111111111111111111111111', balance: 6000, whitelisted: true, known: true },
    { walletAddress: '0x2222222222222222222222222222222222222222', balance: 4000, whitelisted: false, known: false },
];

describe('live holder views', () => {
    it('show balances, shares and the whitelist status', () => {
        const fixture = TestBed.createComponent(HolderTableComponent);
        fixture.componentRef.setInput('holders', fromBackend);
        fixture.detectChanges();

        const rows = Array.from(
            (fixture.nativeElement as HTMLElement).querySelectorAll('tr.mat-mdc-row'),
            (row) => row.textContent?.replace(/\s+/g, ' ') ?? '',
        );
        expect(rows).toHaveLength(2);
        expect(rows[0]).toContain('6,000');
        expect(rows[0]).toContain('60%');
        expect(rows[0]).not.toContain('Not Whitelisted');
        expect(rows[1]).toContain('4,000');
        expect(rows[1]).toContain('40%');
        expect(rows[1]).toContain('Not Whitelisted');
    });

    it('sum the supply and rank the holders', () => {
        const fixture = TestBed.createComponent(HolderDistributionComponent);
        fixture.componentRef.setInput('holders', [...fromBackend].reverse());

        const view = fixture.componentInstance;
        expect(view.totalSupply).toBe(10000);
        expect(view.largestHolderAmount).toBe(6000);
        expect(view.averageBalance).toBe(5000);
        expect(view.topHolders.map((holder) => holder.balance)).toEqual([6000, 4000]);
    });
});
