import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ConnectionService } from './connection.service';
import { environment } from '../../../environments/environment';

describe('ConnectionService', () => {
    let service: ConnectionService;
    let http: HttpTestingController;
    const base = `${environment.apiUrl}/connections`;

    beforeEach(() => {
        TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
        service = TestBed.inject(ConnectionService);
        http = TestBed.inject(HttpTestingController);
    });

    afterEach(() => http.verify());

    it('sends an address as e-mail and anything else as entity number, never in the URL', () => {
        service.lookup(' buyer@example.com ').subscribe();
        const byMail = http.expectOne(`${base}/lookup`);
        expect(byMail.request.method).toBe('POST');
        expect(byMail.request.body).toEqual({ email: 'buyer@example.com' });
        byMail.flush({});

        service.lookup('DEMO-NI-001').subscribe();
        const byNumber = http.expectOne(`${base}/lookup`);
        expect(byNumber.request.body).toEqual({ entityNumber: 'DEMO-NI-001' });
        byNumber.flush({});
    });

    it('posts the decision to the request it is about', () => {
        service.act('c-1', 'accept').subscribe();
        const req = http.expectOne(`${base}/c-1/accept`);
        expect(req.request.method).toBe('POST');
        req.flush({});
    });
});
