import { afterEach, describe, expect, it, vi } from 'vitest';
import { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { AssetService } from '../../../../core/api/asset.service';
import { ConfidentialService } from '../../../../core/api/confidential.service';
import { Erc3643Service, TrustedIssuer } from '../../../../core/api/erc3643.service';
import { MintControlService } from '../../../../core/api/mint-control.service';
import { SlotService } from '../../../../core/api/slot.service';
import { TransactionService, TxRecord } from '../../../../core/api/transaction.service';
import { Asset } from '../../../../core/models';
import { ComplianceTabComponent } from './compliance-tab.component';
import { MintControlTabComponent } from './mint-control-tab.component';
import { TransactionsTabComponent } from './transactions-tab.component';
import { TrustedIssuersTabComponent } from './trusted-issuers-tab.component';

const tokens = { stepUpToken: 'step-up', dualControlToken: 'second-approver' };
const submitted = () => vi.fn().mockReturnValue(of({ txId: 'tx-1' }));

describe('asset screen tabs', () => {
  afterEach(() => vi.unstubAllGlobals());

  function setUp<T>(component: Type<T>, services: [Type<unknown>, unknown][], inputs: Record<string, unknown>) {
    const open = vi.fn().mockReturnValue({ afterClosed: () => of(tokens) });
    const txService = { track: vi.fn(), listTransactions: vi.fn().mockReturnValue(of({ content: [] })) };
    TestBed.configureTestingModule({
      imports: [component],
      providers: [
        { provide: TransactionService, useValue: txService },
        ...services.map(([provide, useValue]) => ({ provide, useValue })),
      ],
    });
    // Overrides rather than providers: a component whose imports provide MatDialog gets its own injector.
    TestBed.overrideProvider(MatDialog, { useValue: { open } });
    TestBed.overrideProvider(MatSnackBar, { useValue: { open: vi.fn() } });
    const fixture = TestBed.createComponent(component);
    for (const [name, value] of Object.entries(inputs)) fixture.componentRef.setInput(name, value);
    fixture.detectChanges();
    return { fixture, component: fixture.componentInstance, open, txService };
  }

  describe('regulatory actions', () => {
    function compliance(isConfidential: boolean) {
      const erc3643 = { forcedTransfer: submitted(), forceBurn: submitted(), getComplianceStatus: vi.fn() };
      const confidential = { forcedTransfer: submitted(), forceBurn: submitted() };
      vi.stubGlobal('confirm', () => true);
      const setup = setUp(ComplianceTabComponent,
        [[Erc3643Service, erc3643], [ConfidentialService, confidential]],
        { assetId: 'a1', deploymentId: 'd1', isConfidential, canMutate: true });
      Object.assign(setup.component, { forceFrom: '0xfrom', forceTo: '0xto', forceAmount: '5', forceReason: 'court order 12/26' });
      return { ...setup, erc3643, confidential };
    }

    it('binds the second approval to the forced transfer that is sent', () => {
      const { component, open, erc3643, confidential } = compliance(false);
      component.executeForceTransfer();

      const body = { from: '0xfrom', to: '0xto', amount: '5', reason: 'court order 12/26' };
      expect(open.mock.calls[0][1].data).toMatchObject({
        action: 'FORCED_TRANSFER_EWG24', target: 'POST /api/v1/assets/a1/erc3643/d1/forced-transfer', targetBody: body,
      });
      expect(erc3643.forcedTransfer).toHaveBeenCalledWith('a1', 'd1', body, tokens);
      expect(confidential.forcedTransfer).not.toHaveBeenCalled();
      expect(component.forceFrom).toBe('');
    });

    it('sends a confidential forced transfer to the confidential endpoint', () => {
      const { component, open, erc3643, confidential } = compliance(true);
      component.executeForceTransfer();

      const body = { from: '0xfrom', to: '0xto', value: '5', legalBasis: 'court order 12/26' };
      expect(open.mock.calls[0][1].data.target)
        .toBe('POST /api/v1/assets/a1/deployments/d1/admin/confidential-forced-transfer');
      expect(confidential.forcedTransfer).toHaveBeenCalledWith('a1', 'd1', body, tokens);
      expect(erc3643.forcedTransfer).not.toHaveBeenCalled();
    });

    it('prefills a correction that did not execute, without its amount', () => {
      const { component } = compliance(true);
      component.prefill({ methodName: 'confidentialForceBurn', params: { from: '0xheld', legalBasis: 'ruling', amount: '9' } } as unknown as TxRecord);

      expect(component.forceBurnFrom).toBe('0xheld');
      expect(component.forceBurnLegalBasis).toBe('ruling');
      expect(component.forceBurnAmount).toBe('');
    });
  });

  describe('mint control', () => {
    function mintControl() {
      const assets = { mint: submitted(), burn: submitted() };
      const setup = setUp(MintControlTabComponent,
        [[AssetService, assets], [SlotService, {}], [MintControlService, { listRules: vi.fn().mockReturnValue(of([])) }]],
        { asset: { id: 'a1', tokenStandard: 'ERC20' } as Asset, deploymentId: 'd1' });
      const changed = vi.fn();
      setup.component.holdersChanged.subscribe(changed);
      return { ...setup, assets, changed };
    }

    it('mints to the chosen holder with both approvals and reports the changed register', () => {
      const { component, open, assets, changed } = mintControl();
      component.mintAddress = '0xholder';
      component.mintAmount = ' 100 ';
      component.mintTokens();

      const body = { toAddress: '0xholder', amount: '100' };
      expect(open.mock.calls[0][1].data).toMatchObject({
        action: 'ISSUER_MINT', target: 'POST /api/v1/assets/a1/deployments/d1/issuer/mint', targetBody: body,
      });
      expect(assets.mint).toHaveBeenCalledWith('a1', 'd1', body, tokens);
      expect(changed).toHaveBeenCalled();
      expect(component.mintAmount).toBeNull();
    });

    it('burns with both approvals', () => {
      const { component, assets, changed } = mintControl();
      component.burnAddress = '0xholder';
      component.burnAmount = '3';
      component.burnTokens();

      expect(assets.burn).toHaveBeenCalledWith('a1', 'd1', { fromAddress: '0xholder', amount: '3' }, tokens);
      expect(changed).toHaveBeenCalled();
    });

    it('refuses a fraction before asking for approval', () => {
      const { component, open } = mintControl();
      component.mintAddress = '0xholder';
      component.mintAmount = '1.5';
      component.mintTokens();

      expect(open).not.toHaveBeenCalled();
    });
  });

  it('loads the transactions without waiting for Refresh', () => {
    const { txService } = setUp(TransactionsTabComponent, [], { deploymentId: 'd1' });

    expect(txService.listTransactions).toHaveBeenCalledWith('d1');
  });

  it('takes a removed trusted issuer off the screen', async () => {
    vi.stubGlobal('confirm', () => true);
    const erc3643 = {
      getTrustedIssuers: vi.fn().mockReturnValue(of([
        { id: 'i1', issuerAddress: '0x1111111111111111111111111111111111111111', claimTopics: [1], addedAt: '2026-01-01T00:00:00Z' },
      ] as unknown as TrustedIssuer[])),
      removeTrustedIssuer: vi.fn().mockReturnValue(of(undefined)),
    };
    const { fixture, component } = setUp(TrustedIssuersTabComponent, [[Erc3643Service, erc3643]],
      { assetId: 'a1', deploymentId: 'd1', suiteDeploymentId: 'd1', canMutate: true });
    const rows = () => (fixture.nativeElement as HTMLElement).querySelectorAll('tr[mat-row]').length;
    await fixture.whenStable();
    expect(rows()).toBe(1);

    component.removeIssuer(component.trustedIssuers[0]);
    await fixture.whenStable();

    expect(rows()).toBe(0);
  });
});
