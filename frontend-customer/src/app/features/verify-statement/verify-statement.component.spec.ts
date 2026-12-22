import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { of, throwError } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { RegisterStatementService } from '../../core/api/register-statement.service';
import { VerifyStatementComponent } from './verify-statement.component';

const ID = '3f8b1c52-9a4e-4d5f-8f0e-1a2b3c4d5e6f';

describe('VerifyStatementComponent', () => {
  const api = { verify: vi.fn() };

  function open(query: Record<string, string>): VerifyStatementComponent {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [
        { provide: RegisterStatementService, useValue: api },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: convertToParamMap(query) } } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: () => undefined } },
      ],
    });
    const component = TestBed.runInInjectionContext(() => new VerifyStatementComponent());
    component.ngOnInit();
    return component;
  }

  beforeEach(() => {
    vi.resetAllMocks();
    api.verify.mockReturnValue(of({ match: true, issuedOn: '2026-03-02', trigger: 'ANNUAL' }));
  });

  it('checks straight away when the link carries both values', () => {
    const component = open({ id: ID, digest: '0xabc' });
    expect(api.verify).toHaveBeenCalledWith(ID, '0xabc');
    expect(component.result?.match).toBe(true);
    expect(component.occasion).toBe('Annual');
  });

  it('forgets the answer as soon as a value changes', () => {
    const component = open({ id: ID, digest: '0xabc' });
    component.reset();
    expect(component.result).toBeNull();
  });

  it('answers no match for something that cannot be a verification number, without asking', () => {
    const component = open({ id: 'nonsense', digest: '0xabc' });
    expect(api.verify).not.toHaveBeenCalled();
    expect(component.result?.match).toBe(false);
  });

  it('distinguishes a failed check from a mismatch', () => {
    api.verify.mockReturnValue(throwError(() => new Error('429')));
    const component = open({ id: ID, digest: '0xabc' });
    expect(component.result).toBeNull();
    expect(component.failed).toBe(true);
  });
});
