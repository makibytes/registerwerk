import { describe, expect, it, vi } from 'vitest';
import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { stepUpDialogSpy, TOKENS } from '../../../shared/components/step-up/step-up-test-helper';
import { OrganizationListComponent } from './organization-list.component';

describe('OrganizationListComponent - registration', () => {
  it('sends the step-up token with the registration', () => {
    const spy = stepUpDialogSpy();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: MatDialog, useValue: spy.dialog },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new OrganizationListComponent());
    component.selectedEntityId = 'e1';
    component.selectedChainId = 'c1';

    component.submitRegister();

    expect(spy.stepUps[0]).toMatchObject({ requireDualControl: false, action: 'Org registration' });
    const request = TestBed.inject(HttpTestingController).expectOne((r) => r.url.endsWith('/org-identity/orgs'));
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${TOKENS.stepUpToken}`);
  });
});
