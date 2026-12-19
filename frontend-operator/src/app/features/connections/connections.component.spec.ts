import { describe, expect, it } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ConnectionsComponent } from './connections.component';
import { environment } from '../../../environments/environment';

describe('ConnectionsComponent', () => {
    it('asks for one page at a time and shows both sides of each request', async () => {
        TestBed.configureTestingModule({
            imports: [ConnectionsComponent],
            providers: [provideHttpClient(), provideHttpClientTesting()],
        });
        const http = TestBed.inject(HttpTestingController);
        const fixture = TestBed.createComponent(ConnectionsComponent);
        await fixture.whenStable();

        http.expectOne(`${environment.apiUrl}/admin/connections?page=0&size=20`).flush({
            content: [{
                id: 'c-1', status: 'ACCEPTED', requestedAt: '2026-12-01T10:00:00Z', decidedAt: null,
                requester: { entityId: 'a', entityNumber: 'IS-1', name: 'Issuer AG' },
                target: { entityId: 'b', entityNumber: 'IN-1', name: 'Investor AG' },
            }],
            totalElements: 1, totalPages: 1, page: 0, size: 20,
        });
        await fixture.whenStable();

        const text = (fixture.nativeElement as HTMLElement).textContent;
        expect(text).toContain('Issuer AG (IS-1)');
        expect(text).toContain('Investor AG (IN-1)');
        http.verify();
    });
});
