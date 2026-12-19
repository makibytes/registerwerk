import { describe, expect, it } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { DataTableComponent } from '@registerwerk/ui';

/** The shared table lives in frontend-shared, which has no test runner of its own. */
describe('rw-data-table paging and sorting', () => {
    const rows = Array.from({ length: 25 }, (_, i) => ({ name: `row ${String(i).padStart(2, '0')}` }));

    it('pages and sorts a table whose rows arrive after it was first shown', async () => {
        TestBed.configureTestingModule({ imports: [DataTableComponent] });
        const fixture = TestBed.createComponent(DataTableComponent);
        fixture.componentRef.setInput('columns', [{ key: 'name', header: 'Name', cell: (r: { name: string }) => r.name }]);
        fixture.componentRef.setInput('state', 'pending');
        await fixture.whenStable();

        fixture.componentRef.setInput('rows', rows);
        fixture.componentRef.setInput('state', 'ready');
        await fixture.whenStable();
        await fixture.whenStable();

        const element = fixture.nativeElement as HTMLElement;
        expect(element.querySelectorAll('tr.mat-mdc-row').length).toBe(20);
        expect(element.querySelector('.mat-mdc-paginator-range-label')?.textContent?.trim()).toContain('of 25');

        const header = element.querySelector('th.mat-sort-header') as HTMLElement;
        header.click();
        header.click();
        await fixture.whenStable();
        expect(element.querySelector('tr.mat-mdc-row')?.textContent?.trim()).toBe('row 24');
    });

    it('sorts a computed column by what it shows', async () => {
        TestBed.configureTestingModule({ imports: [DataTableComponent] });
        const fixture = TestBed.createComponent(DataTableComponent);
        // no row has a property called "label": the cell computes it
        fixture.componentRef.setInput('columns', [{ key: 'label', header: 'Label', cell: (r: { name: string }) => r.name }]);
        fixture.componentRef.setInput('rows', [{ name: 'b' }, { name: 'c' }, { name: 'a' }]);
        await fixture.whenStable();

        const element = fixture.nativeElement as HTMLElement;
        (element.querySelector('th.mat-sort-header') as HTMLElement).click();
        await fixture.whenStable();
        expect([...element.querySelectorAll('tr.mat-mdc-row')].map(r => r.textContent?.trim())).toEqual(['a', 'b', 'c']);
    });
});
