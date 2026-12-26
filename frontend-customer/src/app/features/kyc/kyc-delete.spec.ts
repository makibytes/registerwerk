import { TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';
import { KycService } from '../../core/api/kyc.service';
import { AuthService } from '../../core/auth/auth.service';
import { KycStatusComponent } from './kyc-status.component';

const document = (id: string, deletableByCustomer: boolean) => ({
  id,
  documentType: 'OTHER',
  fileName: `${id}.pdf`,
  sizeBytes: 3,
  uploadedAt: '2026-01-01T00:00:00Z',
  deletableByCustomer,
});

describe('KYC documents: deleting an own upload', () => {
  function setup(roles = ['COMPANY_ADMIN']) {
    const kyc = {
      listDocuments: vi.fn(() => of([document('mine', true), document('reviewed', false)])),
      getKycStatus: vi.fn(() => of({ kycStatus: 'IN_PROGRESS' })),
      getJurisdictionApprovals: vi.fn(() => of([])),
      deleteDocument: vi.fn(() => of(undefined)),
    };
    TestBed.configureTestingModule({
      imports: [KycStatusComponent],
      providers: [
        { provide: KycService, useValue: kyc },
        { provide: AuthService, useValue: { getEntityId: () => 'entity-1', hasRole: (role: string) => roles.includes(role) } },
      ],
    });
    TestBed.overrideProvider(MatDialog, { useValue: { open: () => ({ afterClosed: () => of(true) }) } });
    TestBed.overrideProvider(MatSnackBar, { useValue: { open: vi.fn() } });
    const fixture = TestBed.createComponent(KycStatusComponent);
    fixture.detectChanges();
    return { fixture, kyc };
  }

  it('offers deletion only for documents the company may still delete, and removes the row', async () => {
    const { fixture, kyc } = setup();
    const page = fixture.nativeElement as HTMLElement;
    // The documents table is behind the last tab.
    const tabs = page.querySelectorAll<HTMLElement>('[role="tab"]');
    tabs[tabs.length - 1].click();
    // A tab's content is attached after the switch has run.
    await vi.waitFor(() => {
      fixture.detectChanges();
      expect(page.querySelector('[aria-label="Delete mine.pdf"]')).not.toBeNull();
    });

    expect(page.querySelector('[aria-label="Delete reviewed.pdf"]')).toBeNull();
    page.querySelector<HTMLButtonElement>('[aria-label="Delete mine.pdf"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();

    expect(kyc.deleteDocument).toHaveBeenCalledWith('entity-1', 'mine');
    expect(fixture.componentInstance.documents.map((d) => d.id)).toEqual(['reviewed']);
  });

  it('asks for no documents on behalf of a user who may not read them, and says why', () => {
    const { fixture, kyc } = setup(['TRADER']);
    const page = fixture.nativeElement as HTMLElement;

    expect(kyc.listDocuments).not.toHaveBeenCalled();
    expect(kyc.getKycStatus).toHaveBeenCalled();
    expect(page.textContent).toContain('company administrator');
    expect(page.textContent).not.toContain('All Documents');
    expect(page.querySelector('input[type="file"]')).toBeNull();
  });
});
