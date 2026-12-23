import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { RegisterStatementService } from '../../../core/api/register-statement.service';
import { AuthService } from '../../../core/auth/auth.service';
import { RegisterStatementsComponent } from './register-statements.component';

describe('RegisterStatementsComponent', () => {
  const api = { list: vi.fn(), issue: vi.fn() };
  const snackBar = { open: vi.fn() };

  function component(role: string): RegisterStatementsComponent {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [
        { provide: RegisterStatementService, useValue: api },
        { provide: AuthService, useValue: { hasRole: (r: string) => r === role } },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: ChangeDetectorRef, useValue: { markForCheck: () => undefined } },
      ],
    });
    return TestBed.runInInjectionContext(() => new RegisterStatementsComponent());
  }

  beforeEach(() => {
    vi.resetAllMocks();
    api.list.mockReturnValue(of({ content: [], totalElements: 0, totalPages: 0, page: 0, size: 20 }));
    api.issue.mockReturnValue(of({ deliveryStatus: 'FAILED' }));
  });

  it('filters by delivery status and starts again on the first page', () => {
    const screen = component('REGISTRY_ADMIN');
    screen.ngOnInit();
    expect(api.list).toHaveBeenLastCalledWith(null, 0, 20);

    screen.pageIndex = 3;
    screen.show('FAILED');
    expect(api.list).toHaveBeenLastCalledWith('FAILED', 0, 20);
  });

  it('says when a re-issued statement was not delivered', () => {
    const screen = component('COMPLIANCE_OFFICER');
    screen.issueAgain({ holderId: 'h1' } as never);

    expect(api.issue).toHaveBeenCalledWith('h1');
    expect(snackBar.open).toHaveBeenCalledWith('New statement issued, but not delivered.', 'Dismiss', { duration: 5000 });
  });

  it('offers no issuing to an auditor', () => {
    expect(component('AUDIT').canIssue).toBe(false);
  });
});
