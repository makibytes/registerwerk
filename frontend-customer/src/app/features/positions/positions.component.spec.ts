import { TestBed } from '@angular/core/testing';
import { MatSnackBar } from '@angular/material/snack-bar';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';
import { InvestmentService } from '../../core/api/investment.service';
import { LendingService } from '../../core/api/lending.service';
import { RegisterDocumentService } from '../../core/api/register-document.service';
import { StatementService } from '../../core/api/statement.service';
import { TaxService } from '../../core/api/tax.service';
import { TradingService } from '../../core/api/trading.service';
import { AuthService } from '../../core/auth/auth.service';
import { PlatformCapabilitiesService } from '../../core/feature/platform-capabilities';
import { PositionsComponent } from './positions.component';

describe('My Positions: what each role asks for', () => {
  function setup(roles: string[]) {
    const investments = {
      getMyInvestments: vi.fn(() => of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 200 })),
    };
    const trading = { listSellableHoldings: vi.fn(() => of([])) };
    TestBed.configureTestingModule({
      imports: [PositionsComponent],
      providers: [
        provideRouter([]),
        { provide: InvestmentService, useValue: investments },
        { provide: TradingService, useValue: trading },
        { provide: LendingService, useValue: { listMarkets: () => of([]) } },
        { provide: RegisterDocumentService, useValue: { listAvailable: () => of([]) } },
        { provide: StatementService, useValue: {} },
        { provide: TaxService, useValue: {} },
        { provide: PlatformCapabilitiesService, useValue: { lendingEnabled: () => false } },
        { provide: AuthService, useValue: { hasRole: (role: string) => roles.includes(role) } },
      ],
    });
    TestBed.overrideProvider(MatSnackBar, { useValue: { open: vi.fn() } });
    const fixture = TestBed.createComponent(PositionsComponent);
    fixture.detectChanges();
    return { page: fixture.nativeElement as HTMLElement, investments, trading };
  }

  it('asks for nothing that would be refused to a user without the investor role, and says why', () => {
    const { page, investments, trading } = setup(['COMPANY_ADMIN']);

    expect(investments.getMyInvestments).not.toHaveBeenCalled();
    expect(trading.listSellableHoldings).not.toHaveBeenCalled();
    expect(page.textContent).toContain('Investor role');
    expect(page.textContent).not.toContain('Download Depotauszug');
    expect(page.textContent).toContain('Move to a new wallet');
  });

  it('does not ask an investor who does not trade for sellable holdings', () => {
    const { investments, trading } = setup(['INVESTOR']);

    expect(investments.getMyInvestments).toHaveBeenCalled();
    expect(trading.listSellableHoldings).not.toHaveBeenCalled();
  });

  it('asks a trading investor for both', () => {
    const { investments, trading } = setup(['INVESTOR', 'TRADER']);

    expect(investments.getMyInvestments).toHaveBeenCalled();
    expect(trading.listSellableHoldings).toHaveBeenCalled();
  });
});
