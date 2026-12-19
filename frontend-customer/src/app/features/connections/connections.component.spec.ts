import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ConnectionsComponent } from './connections.component';
import { AuthService } from '../../core/auth/auth.service';
import { Connection, ConnectionStatus } from '../../core/models';
import { environment } from '../../../environments/environment';

const base = `${environment.apiUrl}/connections`;
const party = (name: string) => ({ entityId: name, entityNumber: `N-${name}`, name });
const connection = (status: ConnectionStatus): Connection => ({
    id: `c-${status}`, status, requester: party('Issuer AG'), target: party('Investor AG'),
    requestedAt: '2026-12-01T10:00:00Z', decidedAt: null,
});

describe('ConnectionsComponent', () => {
    let http: HttpTestingController;
    let readOnly: boolean;

    beforeEach(() => {
        readOnly = false;
        TestBed.configureTestingModule({
            imports: [ConnectionsComponent],
            providers: [
                provideHttpClient(), provideHttpClientTesting(),
                { provide: AuthService, useValue: { isImpersonationReadOnly: () => readOnly } },
            ],
        });
        http = TestBed.inject(HttpTestingController);
    });

    afterEach(() => http.verify());

    async function open(sides: { canRequest: boolean; canAnswer: boolean }, rows: Connection[] = []) {
        const fixture = TestBed.createComponent(ConnectionsComponent);
        await fixture.whenStable();
        http.expectOne(`${base}/side`).flush(sides);
        if (sides.canRequest) http.expectOne(`${base}/outgoing`).flush(rows);
        if (sides.canAnswer) http.expectOne(`${base}/incoming`).flush(rows);
        await fixture.whenStable();
        return fixture;
    }

    const buttons = (fixture: ComponentFixture<ConnectionsComponent>) =>
        [...(fixture.nativeElement as HTMLElement).querySelectorAll('button')].map(b => b.textContent?.trim());

    it('offers an investor the answer to an open request, and no way to ask', async () => {
        const fixture = await open({ canRequest: false, canAnswer: true }, [connection('REQUESTED')]);

        expect(fixture.nativeElement.textContent).toContain('Issuer AG');
        expect(fixture.nativeElement.textContent).not.toContain('Find an investor');
        expect(buttons(fixture)).toEqual(['Accept', 'Decline']);
    });

    it('offers an issuer to withdraw what is open and to end what is connected, after asking again', async () => {
        const fixture = await open({ canRequest: true, canAnswer: false },
            [connection('REQUESTED'), connection('ACCEPTED'), connection('DECLINED')]);

        expect(buttons(fixture)).toEqual(['search Look up', 'Withdraw', 'End connection']);
        fixture.componentInstance.ending.set('c-ACCEPTED');
        await fixture.whenStable();
        expect(buttons(fixture)).toContain('Yes, end it');
    });

    it('shows why a lookup found nothing', async () => {
        const fixture = await open({ canRequest: true, canAnswer: false });

        fixture.componentInstance.identifier = 'NOPE';
        fixture.componentInstance.find();
        http.expectOne(`${base}/lookup`)
            .flush({ message: 'No investor was found for that identifier.' }, { status: 404, statusText: 'Not Found' });
        await fixture.whenStable();

        expect(fixture.nativeElement.querySelector('[role="alert"]').textContent)
            .toContain('No investor was found');
    });

    it('shows a read-only support session no actions', async () => {
        readOnly = true;
        const fixture = await open({ canRequest: true, canAnswer: false }, [connection('REQUESTED')]);

        expect(buttons(fixture)).toEqual([]);
    });

    it('tells a user with neither side so', async () => {
        const fixture = await open({ canRequest: false, canAnswer: false });

        expect(fixture.nativeElement.textContent).toContain('Your account acts for neither');
    });
});
