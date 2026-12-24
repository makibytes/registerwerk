import { ChangeDetectorRef, Component, Input, OnChanges, SimpleChanges, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatDividerModule } from '@angular/material/divider';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { ConfidentialService } from '../../../../core/api/confidential.service';
import { Erc3643Service, ComplianceStatus } from '../../../../core/api/erc3643.service';
import { TransactionService, TxRecord } from '../../../../core/api/transaction.service';
import { AssetHolder } from '../../../../core/models';
import { AddressComponent } from '../../../../shared/components/address.component';
import { TAB_STYLES, errorText, isWholeAmount, pickAddress, shortAddress, withDualControl } from './tab-shared';

@Component({
  selector: 'app-compliance-tab',
  standalone: true,
  imports: [
    FormsModule,
    MatButtonModule,
    MatDividerModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressSpinnerModule,
    MatSelectModule,
    MatTableModule,
    MatTooltipModule,
    AddressComponent,
  ],
  styles: [TAB_STYLES],
  template: `
    <div class="tab-content">
      @if (isConfidential) {
        <p style="color:var(--rw-text-secondary);font-size:13px;margin-bottom:16px">
          Confidential ERC-3643 tokens share a single IdentityRegistry/Compliance pair
          configured at deploy time — there is no per-suite compliance-module panel.
          Use the Regulatory Actions below.
        </p>
      } @else if (complianceLoading) {
        <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
      } @else if (complianceStatus) {
        <div class="field-grid" style="margin-bottom:24px">
          <div class="field-item">
            <div class="field-label">Investors</div>
            <div class="field-value">
              {{ complianceStatus.investorCount }}
              @if (complianceStatus.maxInvestors) { / {{ complianceStatus.maxInvestors }} max }
              @else { (no limit) }
            </div>
          </div>
          <div class="field-item">
            <div class="field-label">Max Balance Per Investor</div>
            <div class="field-value">{{ complianceStatus.maxBalance || 'No limit' }}</div>
          </div>
          <div class="field-item">
            <div class="field-label">Transfer Cooldown</div>
            <div class="field-value">{{ complianceStatus.transferCooldown ? (complianceStatus.transferCooldown + 's') : 'Disabled' }}</div>
          </div>
          <div class="field-item">
            <div class="field-label">Blocked Countries</div>
            <div class="field-value">
              @if (complianceStatus.blockedCountries.length === 0) { None }
              @else { {{ complianceStatus.blockedCountries.join(', ') }} }
            </div>
          </div>
        </div>
        <h4 style="font-size:14px;font-weight:500;margin-bottom:8px">Active Modules</h4>
        <table mat-table [dataSource]="complianceStatus.modules">
          <ng-container matColumnDef="type"><th mat-header-cell *matHeaderCellDef>Type</th><td mat-cell *matCellDef="let m">{{ m.moduleType }}</td></ng-container>
          <ng-container matColumnDef="address"><th mat-header-cell *matHeaderCellDef>Address</th><td mat-cell *matCellDef="let m"><app-address [address]="m.moduleAddress" /></td></ng-container>
          <tr mat-header-row *matHeaderRowDef="['type','address']"></tr>
          <tr mat-row *matRowDef="let row; columns: ['type','address'];"></tr>
        </table>
      }

      @if (canMutate) {
      <!-- Admin Actions -->
      <mat-divider style="margin:24px 0" />
      <h4 style="font-size:14px;font-weight:500;margin-bottom:12px">Regulatory Actions</h4>
      <div style="display:flex;flex-direction:column;gap:16px;max-width:480px">
        <!-- Pause / Unpause -->
        <div style="display:flex;gap:8px">
          <button type="button" mat-stroked-button color="warn" (click)="pauseToken()">
            <mat-icon>pause_circle</mat-icon> Pause All Transfers
          </button>
          <button type="button" mat-stroked-button color="primary" (click)="unpauseToken()">
            <mat-icon>play_circle</mat-icon> Unpause Transfers
          </button>
        </div>
        <!-- Freeze -->
        <div class="mint-form">
          <div class="form-row">
            <mat-form-field appearance="outline">
              <mat-label>Address to Freeze/Unfreeze</mat-label>
              <input matInput [(ngModel)]="freezeAddress" placeholder="0x..." />
              <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                      (click)="pickAddress('WALLET', 'Select address to freeze', a => freezeAddress = a)">
                <mat-icon style="font-size:18px">contacts</mat-icon>
              </button>
            </mat-form-field>
            <button type="button" mat-stroked-button color="warn" [disabled]="!freezeAddress" (click)="freezeAddr()" style="height:56px">Freeze</button>
            <button type="button" mat-stroked-button color="primary" [disabled]="!freezeAddress" (click)="unfreezeAddr()" style="height:56px">Unfreeze</button>
          </div>
        </div>
        <!-- Forced Transfer -->
        <!-- No "Forced Approve" here: T-REX/ERC-3643 has no forcedApprove agent
             operation (approvals are between owner/spender, not registry-forced). -->
        <div class="mint-form">
          <p style="font-size:12px;color:var(--rw-text-muted);margin:0 0 4px">Forced Transfer (§ eWpG / MiCAR Art. 36)</p>
          <mat-form-field appearance="outline">
            <mat-label>From Address</mat-label>
            <input matInput [(ngModel)]="forceFrom" placeholder="0x..." />
            <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                    (click)="pickAddress('WALLET', 'Select source wallet', a => forceFrom = a)">
              <mat-icon style="font-size:18px">contacts</mat-icon>
            </button>
          </mat-form-field>
          <mat-form-field appearance="outline">
            <mat-label>To (registered holder)</mat-label>
            <mat-select [(ngModel)]="forceTo" data-testid="force-to">
              @if (forceTo && !isRecipient(forceTo)) {
                <mat-option [value]="forceTo">{{ forceTo }} (not in the register list)</mat-option>
              }
              @for (h of mintRecipients; track h.walletAddress) {
                <mat-option [value]="h.walletAddress">{{ h.walletAddress }}</mat-option>
              }
            </mat-select>
            <mat-hint>Only ACTIVE, KYC-approved, screened holders of this asset are accepted; onboard a new holder first.</mat-hint>
          </mat-form-field>
          <div class="form-row">
            <mat-form-field appearance="outline">
              <mat-label>Amount</mat-label>
              <input matInput type="text" inputmode="numeric" autocomplete="off" [(ngModel)]="forceAmount" placeholder="Base units, e.g. 1000" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Legal Basis / Reason</mat-label>
              <input matInput [(ngModel)]="forceReason" placeholder="AWG §17 … (min. 10 characters)" />
            </mat-form-field>
          </div>
          <div>
            <button type="button" mat-raised-button color="warn"
                    [disabled]="!forceFrom || !forceTo || !forceAmount"
                    (click)="executeForceTransfer()">
              <mat-icon>swap_horiz</mat-icon> Execute Forced Transfer
            </button>
          </div>
        </div>
        <!-- Force Burn -->
        <div class="mint-form">
          <p style="font-size:12px;color:var(--rw-text-muted);margin:0 0 4px">Force Burn (eWpG §26 / MiCAR Art. 94)</p>
          <div class="form-row">
            <mat-form-field appearance="outline">
              <mat-label>From Address</mat-label>
              <input matInput [(ngModel)]="forceBurnFrom" placeholder="0x..." />
              <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                      (click)="pickAddress('WALLET', 'Select holder wallet', a => forceBurnFrom = a)">
                <mat-icon style="font-size:18px">contacts</mat-icon>
              </button>
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Amount</mat-label>
              <input matInput type="text" inputmode="numeric" autocomplete="off" [(ngModel)]="forceBurnAmount" placeholder="Base units, e.g. 1000" />
            </mat-form-field>
          </div>
          <mat-form-field appearance="outline">
            <mat-label>Legal Basis</mat-label>
            <input matInput [(ngModel)]="forceBurnLegalBasis" placeholder="eWpG §26 … (min. 10 characters)" />
          </mat-form-field>
          <div>
            <button type="button" mat-raised-button color="warn"
                    [disabled]="!forceBurnFrom || !forceBurnAmount"
                    (click)="executeForceBurn()">
              <mat-icon>local_fire_department</mat-icon> Force Burn
            </button>
          </div>
        </div>
      </div>
      }
    </div>
  `,
})
export class ComplianceTabComponent implements OnChanges {
  @Input({ required: true }) assetId!: string;
  /** The deployment the actions go to. */
  @Input() deploymentId: string | null = null;
  /** The confirmed T-REX deployment whose compliance is shown; null for confidential tokens. */
  @Input() suiteDeploymentId: string | null = null;
  @Input() isConfidential = false;
  @Input() canMutate = false;
  @Input() holders: AssetHolder[] = [];

  private readonly erc3643Service = inject(Erc3643Service);
  private readonly confidentialService = inject(ConfidentialService);
  private readonly txService = inject(TransactionService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  complianceLoading = false;
  complianceStatus: ComplianceStatus | null = null;

  freezeAddress = '';
  forceFrom = '';
  forceTo = '';
  forceAmount = '';
  forceReason = '';
  forceBurnFrom = '';
  forceBurnAmount = '';
  forceBurnLegalBasis = '';

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['suiteDeploymentId'] && this.suiteDeploymentId) this.loadComplianceStatus(this.suiteDeploymentId);
  }

  private loadComplianceStatus(deploymentId: string): void {
    this.complianceLoading = true;
    this.erc3643Service.getComplianceStatus(this.assetId, deploymentId).subscribe({
      next: (s) => { this.complianceStatus = s; this.complianceLoading = false; this.cdr.markForCheck(); },
      error: () => { this.complianceLoading = false; this.cdr.markForCheck(); },
    });
  }

  get mintRecipients(): { walletAddress: string }[] {
    return this.holders
      .map(h => ({ walletAddress: h.address }))
      .filter(h => !!h.walletAddress);
  }

  isRecipient(address: string): boolean {
    return this.mintRecipients.some(h => h.walletAddress === address);
  }

  pickAddress(mode: 'WALLET' | 'CONTRACT' | 'ANY', title: string, callback: (address: string) => void): void {
    pickAddress(this.dialog, mode, title, (address) => { callback(address); this.cdr.markForCheck(); });
  }

  /** Prefills the forced-transfer / force-burn form from a correction that did not execute. The amount
   *  is left empty on purpose: the ordered amount already failed, so the operator must enter the
   *  corrected amount (and it goes through step-up + 4-eyes again). */
  prefill(tx: TxRecord): void {
    const str = (v: unknown) => (typeof v === 'string' ? v : '');
    if (tx.methodName === 'confidentialForcedTransfer') {
      this.forceFrom = str(tx.params['from']);
      this.forceTo = str(tx.params['to']);
      this.forceAmount = '';
      this.forceReason = str(tx.params['legalBasis']);
    } else {
      this.forceBurnFrom = str(tx.params['from']);
      this.forceBurnAmount = '';
      this.forceBurnLegalBasis = str(tx.params['legalBasis']);
    }
    this.snackBar.open(
      `Correction prefilled (ordered ${str(tx.params['amount']) || '?'} was not executed) — enter the corrected amount.`,
      'OK', { duration: 5000 });
    this.cdr.markForCheck();
  }

  pauseToken(): void {
    const depId = this.deploymentId;
    if (!depId || !confirm('Pause all token transfers?')) return;
    const pause$ = this.isConfidential
      ? this.confidentialService.pause(this.assetId, depId)
      : this.erc3643Service.pause(this.assetId, depId);
    pause$.subscribe({
      next: (r) => this.txService.track(r.txId, 'Pause token'),
      error: (err) => this.showActionError('Failed to pause token.', err),
    });
  }

  unpauseToken(): void {
    const depId = this.deploymentId;
    if (!depId) return;
    const unpause$ = this.isConfidential
      ? this.confidentialService.unpause(this.assetId, depId)
      : this.erc3643Service.unpause(this.assetId, depId);
    unpause$.subscribe({
      next: (r) => this.txService.track(r.txId, 'Unpause token'),
      error: (err) => this.showActionError('Failed to unpause token.', err),
    });
  }

  freezeAddr(): void {
    const depId = this.deploymentId;
    if (!depId || !this.freezeAddress) return;
    const addr = this.freezeAddress;
    const freeze$ = this.isConfidential
      ? this.confidentialService.setAddressFrozen(this.assetId, depId, addr, true)
      : this.erc3643Service.freezeAddress(this.assetId, depId, addr);
    freeze$.subscribe({
      next: (r) => { this.txService.track(r.txId, `Freeze ${addr.slice(0, 8)}…`); this.freezeAddress = ''; this.cdr.markForCheck(); },
      error: (err) => this.showActionError('Failed to freeze address.', err),
    });
  }

  unfreezeAddr(): void {
    const depId = this.deploymentId;
    if (!depId || !this.freezeAddress) return;
    const addr = this.freezeAddress;
    // T3-16: step-up + second approver; the backend refuses while a Sperrvermerk covers the address.
    withDualControl(this.dialog, 'UNFREEZE', 'Unfreeze address', (tokens) => {
      const unfreeze$ = this.isConfidential
        ? this.confidentialService.setAddressFrozen(this.assetId, depId, addr, false, tokens)
        : this.erc3643Service.unfreezeAddress(this.assetId, depId, addr, tokens);
      unfreeze$.subscribe({
        next: (r) => { this.txService.track(r.txId, `Unfreeze ${addr.slice(0, 8)}…`); this.freezeAddress = ''; this.cdr.markForCheck(); },
        error: (err) => this.showActionError('Failed to unfreeze address.', err),
      });
    }, this.isConfidential
      ? `POST /api/v1/assets/${this.assetId}/deployments/${depId}/admin/confidential-unfreeze`
      : `POST /api/v1/assets/${this.assetId}/erc3643/${depId}/unfreeze`);
  }

  executeForceTransfer(): void {
    const depId = this.deploymentId;
    if (!depId || !this.forceFrom || !this.forceTo || !this.forceAmount) return;
    if (!isWholeAmount(this.forceAmount)) {
      this.snackBar.open('The amount must be a whole number greater than 0 (base units).', 'OK', { duration: 5000 });
      return;
    }
    if ((this.forceReason ?? '').trim().length < 10) {
      this.snackBar.open('The legal basis / reason needs at least 10 characters.', 'OK', { duration: 5000 });
      return;
    }
    const from = this.forceFrom, to = this.forceTo, amount = this.forceAmount.trim(), reason = this.forceReason.trim();
    if (!confirm(`Execute forced transfer of ${amount} from ${from} to ${shortAddress(to)}?`)) return;
    // Step-up + 4-eyes (FORCED_TRANSFER_EWG24). The destination must be an ACTIVE registered holder (P4C-2);
    // the confidential variant needs a Zama-relayer round-trip on the backend to encrypt the amount.
    withDualControl(this.dialog, 'FORCED_TRANSFER_EWG24', `Forced transfer of ${amount} to ${shortAddress(to)}`, (tokens) => {
      const forcedTransfer$ = this.isConfidential
        ? this.confidentialService.forcedTransfer(this.assetId, depId, { from, to, value: amount, legalBasis: reason }, tokens)
        : this.erc3643Service.forcedTransfer(this.assetId, depId, { from, to, amount, reason }, tokens);
      forcedTransfer$.subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Forced transfer');
          this.snackBar.open(`Forced transfer submitted to ${r.destinationHolder ?? shortAddress(to)}`, 'OK', { duration: 5000 });
          this.forceFrom = ''; this.forceTo = ''; this.forceAmount = ''; this.forceReason = '';
          this.cdr.markForCheck();
        },
        error: (err) => this.showActionError('Forced transfer failed.', err),
      });
    }, this.isConfidential
      ? `POST /api/v1/assets/${this.assetId}/deployments/${depId}/admin/confidential-forced-transfer`
      : `POST /api/v1/assets/${this.assetId}/erc3643/${depId}/forced-transfer`,
    this.isConfidential ? { from, to, value: amount, legalBasis: reason } : { from, to, amount, reason });
  }

  executeForceBurn(): void {
    const depId = this.deploymentId;
    if (!depId || !this.forceBurnFrom || !this.forceBurnAmount) return;
    if (!isWholeAmount(this.forceBurnAmount)) {
      this.snackBar.open('The amount must be a whole number greater than 0 (base units).', 'OK', { duration: 5000 });
      return;
    }
    if ((this.forceBurnLegalBasis ?? '').trim().length < 10) {
      this.snackBar.open('The legal basis needs at least 10 characters.', 'OK', { duration: 5000 });
      return;
    }
    const from = this.forceBurnFrom, amount = this.forceBurnAmount.trim(), legalBasis = this.forceBurnLegalBasis.trim();
    if (!confirm(`Force burn ${amount} from ${from}?`)) return;
    withDualControl(this.dialog, 'FORCE_BURN_EWG26', `Force burn of ${amount} from ${shortAddress(from)}`, (tokens) => {
      const forceBurn$ = this.isConfidential
        ? this.confidentialService.forceBurn(this.assetId, depId, { from, value: amount, legalBasis }, tokens)
        : this.erc3643Service.forceBurn(this.assetId, depId, { from, amount, legalBasis }, tokens);
      forceBurn$.subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Force burn');
          this.forceBurnFrom = ''; this.forceBurnAmount = ''; this.forceBurnLegalBasis = '';
          this.cdr.markForCheck();
        },
        error: (err) => this.showActionError('Forced burn failed.', err),
      });
    }, this.isConfidential
      ? `POST /api/v1/assets/${this.assetId}/deployments/${depId}/admin/force-burn-confidential`
      : `POST /api/v1/assets/${this.assetId}/erc3643/${depId}/force-burn`,
    this.isConfidential ? { from, value: amount, legalBasis } : { from, amount, legalBasis });
  }

  private showActionError(fallback: string, error: { error?: { message?: string } }): void {
    this.snackBar.open(errorText(error, fallback), 'Dismiss', { duration: 5000 });
  }
}
