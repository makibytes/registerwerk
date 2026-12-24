import { ChangeDetectorRef, Component, Input, OnChanges, SimpleChanges, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import {
  GasSponsorshipService, GasSponsorshipPolicy, GasSponsor, GasSponsorshipOnchainStatus,
} from '../../../../core/api/gas-sponsorship.service';
import { TAB_STYLES, errorText } from './tab-shared';

@Component({
  selector: 'app-gas-sponsorship-tab',
  standalone: true,
  imports: [
    FormsModule,
    MatButtonModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressSpinnerModule,
    MatSelectModule,
  ],
  styles: [TAB_STYLES],
  template: `
    <div class="tab-content">
      <p style="font-size:13px;color:var(--rw-text-secondary);margin:0 0 16px;max-width:640px">
        Sponsor gas fees for this deployment's investors so they can transact without
        holding native gas tokens, via the <code>EwpgPaymaster</code> ERC-4337 paymaster.
        Set a deployment-specific override here, or leave it unset to inherit the
        issuer's default (configured on the issuer's Customers page). If neither is
        configured, investors pay their own gas.
      </p>

      @if (gasSponsorshipLoading) {
        <div class="spinner-wrap"><mat-spinner diameter="28" /></div>
      } @else {
        <div style="display:flex;align-items:center;gap:10px;margin-bottom:20px;padding:12px 16px;border:1px solid var(--rw-border);border-radius:var(--rw-radius);background:var(--rw-surface)">
          <mat-icon [style.color]="effectiveGasPolicy ? 'var(--rw-approved-fg)' : 'var(--rw-text-muted)'">
            {{ effectiveGasPolicy ? 'local_gas_station' : 'money_off' }}
          </mat-icon>
          @if (effectiveGasPolicy) {
            <span style="font-size:13px">
              Currently sponsored by <strong>{{ effectiveGasPolicy.sponsor === 'ISSUER' ? 'the issuer' : 'the operator' }}</strong>,
              up to {{ effectiveGasPolicy.monthlyCapEth ?? 'an unlimited' }} ETH/month
              — {{ effectiveGasPolicy.assetDeploymentId ? 'a deployment-specific override' : "inherited from the issuer's default" }}.
            </span>
          } @else {
            <span style="font-size:13px;color:var(--rw-text-secondary)">No gas sponsorship configured — investors pay their own gas.</span>
          }
        </div>

        @if (effectiveGasPolicy && gasOnchainUnavailable) {
          <div role="status" style="margin-bottom:20px;font-size:13px;color:var(--rw-text-secondary)">On-chain paymaster status is unavailable (could not be loaded).</div>
        }
        @if (effectiveGasPolicy && gasOnchain) {
          <div style="margin-bottom:20px;padding:12px 16px;border:1px solid var(--rw-border);border-radius:var(--rw-radius);background:var(--rw-surface);font-size:13px">
            <div style="font-weight:500;margin-bottom:8px">On-chain (EwpgPaymaster)</div>
            @if (gasOnchain.status === 'NO_POLICY') {
              <span style="color:var(--rw-text-secondary)">No sponsorship policy applies to this deployment.</span>
            } @else if (gasOnchain.status === 'NO_CHAIN') {
              <span style="color:var(--rw-text-secondary)">This deployment is not on an EVM chain yet — nothing to read on chain.</span>
            } @else if (gasOnchain.status === 'NOT_CONFIGURED' || !gasOnchain.configured) {
              <span style="color:var(--rw-pending-fg)">Not configured: no paymaster address is set for {{ gasOnchain.chainIdentifier }}, so no vouchers are issued and investors pay their own gas.</span>
            } @else if (gasOnchain.error) {
              <span style="color:var(--rw-rejected-fg)">Could not read the paymaster: {{ gasOnchain.error }}</span>
            } @else if (!gasOnchain.registered) {
              <span style="color:var(--rw-pending-fg)">Policy not registered on chain yet. The funder must call
                <code>registerPolicy</code> with id <code style="word-break:break-all">{{ gasOnchain.policyId }}</code>
                from a wallet whose organisation holds the <code>paymaster.register-policy</code> permission
                (grant it to the funder's organisation first; <code>paymaster.configure</code> is for the operator
                organisation only).</span>
            } @else {
              <div style="display:grid;grid-template-columns:max-content 1fr;gap:4px 16px">
                <span style="color:var(--rw-text-secondary)">Status</span>
                <span [style.color]="gasOnchain.active ? 'var(--rw-approved-fg)' : 'var(--rw-rejected-fg)'">{{ gasOnchain.active ? 'Active' : 'Inactive' }}</span>
                <span style="color:var(--rw-text-secondary)">Available</span>
                <span>{{ formatWei(gasOnchain.balanceWei) }} ETH</span>
                <span style="color:var(--rw-text-secondary)">Reserved (in-flight)</span>
                <span>{{ formatWei(gasOnchain.reservedWei) }} ETH</span>
                <span style="color:var(--rw-text-secondary)">Per-org cap</span>
                <span>{{ formatWei(gasOnchain.orgBudgetCapWei) }} ETH</span>
                <span style="color:var(--rw-text-secondary)">Funder</span>
                <code style="word-break:break-all">{{ gasOnchain.funder }}</code>
                <span style="color:var(--rw-text-secondary)">Voucher signer</span>
                <code style="word-break:break-all">{{ gasOnchain.signer }}</code>
              </div>
              @if (gasOnchain.active && !effectiveGasPolicy.active) {
                <p style="margin:8px 0 0;color:var(--rw-pending-fg)">Deactivated here, still active on chain — the funder or an operator-organisation wallet holding <code>paymaster.configure</code> should call <code>setPolicyActive(policyId, false)</code>.</p>
              }
            }
          </div>
        }

        @if (canMutate) {
        <h3 style="font-size:14px;font-weight:500;margin:0 0 12px">Set a deployment-specific override</h3>
        <div class="mint-form">
          <mat-form-field appearance="outline">
            <mat-label>Sponsor</mat-label>
            <mat-select [(ngModel)]="gasSponsor">
              <mat-option value="ISSUER">Issuer</mat-option>
              <mat-option value="OPERATOR">Operator</mat-option>
            </mat-select>
          </mat-form-field>
          <mat-form-field appearance="outline">
            <mat-label>Monthly cap (ETH)</mat-label>
            <input matInput type="number" min="0" step="0.01" [(ngModel)]="gasMonthlyCapEth" />
          </mat-form-field>
          <div style="display:flex;gap:8px">
            <button type="button" mat-raised-button color="primary" (click)="saveGasSponsorshipOverride()">
              <mat-icon>save</mat-icon>
              Save override
            </button>
            @if (effectiveGasPolicy?.assetDeploymentId) {
              <button type="button" mat-stroked-button color="warn" (click)="deactivateGasSponsorshipOverride()">
                <mat-icon>remove_circle_outline</mat-icon>
                Remove override
              </button>
            }
          </div>
        </div>
        }
      }
    </div>
  `,
})
export class GasSponsorshipTabComponent implements OnChanges {
  @Input({ required: true }) assetId!: string;
  @Input({ required: true }) deploymentId!: string;
  @Input() canMutate = false;

  private readonly gasSponsorshipService = inject(GasSponsorshipService);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  gasSponsorshipLoading = false;
  effectiveGasPolicy: GasSponsorshipPolicy | null = null;
  gasSponsor: GasSponsor = 'ISSUER';
  gasMonthlyCapEth: number | null = 0.1;
  gasOnchain: GasSponsorshipOnchainStatus | null = null;
  gasOnchainUnavailable = false;

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['deploymentId'] && this.deploymentId) this.loadGasSponsorship();
  }

  loadGasSponsorship(): void {
    this.gasSponsorshipLoading = true;
    this.gasSponsorshipService.getEffectivePolicy(this.assetId, this.deploymentId).subscribe({
      next: (policy) => {
        this.effectiveGasPolicy = policy;
        this.gasSponsor = policy?.sponsor ?? 'ISSUER';
        this.gasMonthlyCapEth = policy?.monthlyCapEth != null ? Number(policy.monthlyCapEth) : 0.1;
        this.gasSponsorshipLoading = false;
        this.cdr.markForCheck();
        this.loadGasOnchain();
      },
      error: () => { this.gasSponsorshipLoading = false; this.cdr.markForCheck(); },
    });
  }

  private loadGasOnchain(): void {
    this.gasOnchain = null;
    if (!this.effectiveGasPolicy) return;
    this.gasSponsorshipService.getOnchainStatus(this.assetId, this.deploymentId).subscribe({
      next: (status) => { this.gasOnchain = status; this.gasOnchainUnavailable = false; this.cdr.markForCheck(); },
      error: (err) => {
        this.gasOnchain = null;
        this.gasOnchainUnavailable = err?.status !== 404;
        this.cdr.markForCheck();
      },
    });
  }

  /** Wei (decimal string) → ETH with up to 6 decimals, bigint-exact. */
  formatWei(wei: string | null): string {
    if (wei == null) return '—';
    const v = BigInt(wei);
    const whole = v / 10n ** 18n;
    const frac = ((v % 10n ** 18n) / 10n ** 12n).toString().padStart(6, '0').replace(/0+$/, '');
    return frac ? `${whole}.${frac}` : whole.toString();
  }

  saveGasSponsorshipOverride(): void {
    this.gasSponsorshipService.createForDeployment(this.assetId, this.deploymentId, {
      sponsor: this.gasSponsor,
      monthlyCapEth: this.gasMonthlyCapEth ?? undefined,
    }).subscribe({
      next: (policy) => {
        this.effectiveGasPolicy = policy;
        this.snackBar.open('Gas sponsorship override saved.', 'OK', { duration: 3000 });
        this.cdr.markForCheck();
      },
      error: (err) => this.snackBar.open(errorText(err, 'Failed to save gas sponsorship override.'), 'OK', { duration: 4000 }),
    });
  }

  deactivateGasSponsorshipOverride(): void {
    const policyId = this.effectiveGasPolicy?.id;
    if (!policyId || !confirm('Remove this deployment\'s gas sponsorship override? It will fall back to the issuer default, if any.')) return;
    this.gasSponsorshipService.deactivate(policyId).subscribe({
      next: () => {
        this.snackBar.open('Override removed — vouchers stop now; deactivate the policy on chain too.', 'OK', { duration: 5000 });
        this.loadGasSponsorship();
      },
      error: (err) => this.snackBar.open(errorText(err, 'Failed to remove override.'), 'OK', { duration: 4000 }),
    });
  }
}
