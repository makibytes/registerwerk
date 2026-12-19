import { ChangeDetectionStrategy, ChangeDetectorRef, Component, Input, inject } from '@angular/core';
import { APPROVER_TOKEN_CONSUMED, showActionError } from '../../../../shared/utils/action-error';
import { MatSnackBar } from '@angular/material/snack-bar';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatTabsModule } from '@angular/material/tabs';
import { SolanaAdminService } from '../../../../core/api/solana-admin.service';
import { TransactionService } from '../../../../core/api/transaction.service';
import { StepUpDialogComponent } from '../../../../shared/components/step-up/step-up-dialog.component';

/**
 * Operator controls for Solana mints. Every mint (SPL, SPL_2022, SPL_2022_BOND, SPL_2022_CONFIDENTIAL) has
 * freeze and thaw; the BOND and CONFIDENTIAL presets also freeze new accounts by default and add pause and
 * the permanent delegate (forced transfer and burn). Wraps `SolanaTokenAdminController`.
 */
@Component({
  selector: 'app-solana-admin',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, MatButtonModule, MatIconModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatTabsModule],
  template: `
    <div class="sa-shell">
      <p class="dimmed small" style="margin:0 0 1.25rem">
        @if (hasRegistryControls) {
          New token accounts start frozen: thawing one admits its owner. Forced transfer and burn use the
          Token-2022 permanent delegate (eWpG §24/§26) and work on frozen accounts too.
        } @else {
          This mint has no permanent delegate or pause authority: only freeze and thaw are available.
        }
      </p>
      @if (tokenStandard === 'SPL_2022_CONFIDENTIAL') {
        <p class="sa-warning small" role="note">
          <mat-icon>warning</mat-icon>
          The permanent delegate reaches only the public balance. A holder's confidential balance cannot be
          force-transferred or burned by the registry; you can only freeze the account.
        </p>
      }

      <mat-tab-group animationDuration="150ms">
        @if (hasRegistryControls) {
        <mat-tab label="Forced Transfer">
          <div class="sa-form">
            <mat-form-field appearance="outline">
              <mat-label>From token account</mat-label>
              <input matInput [(ngModel)]="transferForm.fromTokenAccount" placeholder="base58 account" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>To token account</mat-label>
              <input matInput [(ngModel)]="transferForm.toTokenAccount" placeholder="base58 account" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Destination owner wallet (registered holder)</mat-label>
              <input matInput [(ngModel)]="transferForm.toOwnerWallet" placeholder="base58 wallet of the holder owning the account" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Amount (register units)</mat-label>
              <input matInput [(ngModel)]="transferForm.amount" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Legal basis</mat-label>
              <input matInput [(ngModel)]="transferForm.legalBasis" placeholder="e.g. BaFin Bescheid Az. 2025-001" />
            </mat-form-field>
            <button type="button" mat-raised-button color="warn"
                    [disabled]="!transferForm.fromTokenAccount || !transferForm.toTokenAccount || !transferForm.toOwnerWallet || !transferForm.amount || !transferForm.legalBasis"
                    (click)="submitForcedTransfer()">
              <mat-icon>gavel</mat-icon>
              Forced Transfer (step-up + 4-eyes)
            </button>
          </div>
        </mat-tab>

        <mat-tab label="Force Burn">
          <div class="sa-form">
            <mat-form-field appearance="outline">
              <mat-label>Token account</mat-label>
              <input matInput [(ngModel)]="burnForm.tokenAccount" placeholder="base58 account" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Amount (register units)</mat-label>
              <input matInput [(ngModel)]="burnForm.amount" />
            </mat-form-field>
            <mat-form-field appearance="outline">
              <mat-label>Legal basis</mat-label>
              <input matInput [(ngModel)]="burnForm.legalBasis" placeholder="e.g. BaFin Einziehungsverfügung Az. 2025-002" />
            </mat-form-field>
            <button type="button" mat-raised-button color="warn"
                    [disabled]="!burnForm.tokenAccount || !burnForm.amount || !burnForm.legalBasis"
                    (click)="submitForceBurn()">
              <mat-icon>local_fire_department</mat-icon>
              Force Burn (step-up + 4-eyes)
            </button>
          </div>
        </mat-tab>
        }

        <mat-tab label="Freeze / Thaw">
          <div class="sa-form">
            <mat-form-field appearance="outline">
              <mat-label>Token account</mat-label>
              <input matInput [(ngModel)]="freezeAccount" placeholder="base58 account" />
            </mat-form-field>
            <div class="sa-row-actions">
              <button type="button" mat-stroked-button color="warn" [disabled]="!freezeAccount" (click)="submitFreeze()">
                <mat-icon>lock</mat-icon>
                Freeze
              </button>
              <button type="button" mat-stroked-button [disabled]="!freezeAccount" (click)="submitThaw()">
                <mat-icon>lock_open</mat-icon>
                Thaw (step-up + 4-eyes)
              </button>
            </div>
          </div>
        </mat-tab>

        @if (hasRegistryControls) {
          <mat-tab label="Pause">
            <div class="sa-form">
              <p class="dimmed small">
                Pausing stops every transfer, mint and burn of the token, including your own forced operations.
              </p>
              <div class="sa-row-actions">
                <button type="button" mat-stroked-button color="warn" (click)="submitPause(true)">
                  <mat-icon>pause</mat-icon>
                  Pause token
                </button>
                <button type="button" mat-stroked-button (click)="submitPause(false)">
                  <mat-icon>play_arrow</mat-icon>
                  Resume token
                </button>
              </div>
            </div>
          </mat-tab>
        }
      </mat-tab-group>
    </div>
  `,
  styles: [`
    :host { display: block; }
    .sa-shell { padding: 1.5rem 0; }
    .dimmed { color: var(--rw-text-secondary); }
    .small { font-size: .8125rem; }
    .sa-form { display: flex; flex-direction: column; gap: 4px; max-width: 480px; padding: 1.25rem 0; }
    .sa-row-actions { display: flex; gap: 12px; margin-top: 8px; }
    .sa-warning { display: flex; gap: 8px; align-items: flex-start; max-width: 640px; color: var(--rw-text-warning); }
  `],
})
export class SolanaAdminComponent {
  @Input() assetId!: string;
  @Input() deploymentId!: string;
  @Input() tokenStandard!: string;

  /** Whether the mint has the permanent delegate and pause authority. */
  get hasRegistryControls(): boolean {
    return this.tokenStandard === 'SPL_2022_BOND' || this.tokenStandard === 'SPL_2022_CONFIDENTIAL';
  }

  private readonly service = inject(SolanaAdminService);
  private readonly txService = inject(TransactionService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  transferForm = { fromTokenAccount: '', toTokenAccount: '', toOwnerWallet: '', amount: '', legalBasis: '' };
  burnForm = { tokenAccount: '', amount: '', legalBasis: '' };
  freezeAccount = '';

  submitForcedTransfer(): void {
    const ref = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Forced transfer of SPL tokens from ${this.transferForm.fromTokenAccount} to ${this.transferForm.toTokenAccount}`,
        action: 'FORCED_TRANSFER_EWG24',
        target: `POST /api/v1/assets/${this.assetId}/deployments/${this.deploymentId}/solana-admin/forced-transfer`,
        targetBody: { ...this.transferForm },
      },
      width: '500px',
      disableClose: true,
    });

    ref.afterClosed().subscribe((result) => {
      if (!result) return;
      this.service.forcedTransfer(this.assetId, this.deploymentId, this.transferForm, result.stepUpToken, result.dualControlToken!).subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'SPL forced transfer');
          this.transferForm = { fromTokenAccount: '', toTokenAccount: '', toOwnerWallet: '', amount: '', legalBasis: '' };
          this.cdr.markForCheck();
        },
        error: (err) => this.fail('Forced transfer failed.', err, true),
      });
    });
  }

  submitForceBurn(): void {
    const ref = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Forced burn of SPL tokens on account ${this.burnForm.tokenAccount}`,
        action: 'FORCE_BURN_EWG26',
        target: `POST /api/v1/assets/${this.assetId}/deployments/${this.deploymentId}/solana-admin/force-burn`,
        targetBody: { ...this.burnForm },
      },
      width: '500px',
      disableClose: true,
    });

    ref.afterClosed().subscribe((result) => {
      if (!result) return;
      this.service.forceBurn(this.assetId, this.deploymentId, this.burnForm, result.stepUpToken, result.dualControlToken!).subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'SPL force burn');
          this.burnForm = { tokenAccount: '', amount: '', legalBasis: '' };
          this.cdr.markForCheck();
        },
        error: (err) => this.fail('Force burn failed.', err, true),
      });
    });
  }

  submitFreeze(): void {
    this.service.freeze(this.assetId, this.deploymentId, this.freezeAccount).subscribe({
      next: (r) => {
        this.txService.track(r.txId, `Freeze ${this.freezeAccount.slice(0, 8)}…`);
        this.freezeAccount = '';
        this.cdr.markForCheck();
      },
      error: (err) => this.fail('Freeze failed.', err),
    });
  }

  submitThaw(): void {
    const tokenAccount = this.freezeAccount;
    const ref = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Thaw SPL token account ${tokenAccount}`,
        action: 'UNFREEZE',
        target: `POST /api/v1/assets/${this.assetId}/deployments/${this.deploymentId}/solana-admin/thaw`,
        targetBody: { tokenAccount },
      },
      width: '500px',
      disableClose: true,
    });

    ref.afterClosed().subscribe((result) => {
      if (!result) return;
      this.service.thaw(this.assetId, this.deploymentId, tokenAccount, result.stepUpToken, result.dualControlToken!).subscribe({
        next: (r) => {
          this.txService.track(r.txId, `Thaw ${tokenAccount.slice(0, 8)}…`);
          this.freezeAccount = '';
          this.cdr.markForCheck();
        },
        error: (err) => this.fail('Thaw failed.', err, true),
      });
    });
  }

  submitPause(pause: boolean): void {
    const call = pause
      ? this.service.pause(this.assetId, this.deploymentId)
      : this.service.resume(this.assetId, this.deploymentId);
    const label = pause ? 'Pause token' : 'Resume token';
    call.subscribe({
      next: (r) => this.txService.track(r.txId, label),
      error: (err) => this.fail(`${label} failed.`, err),
    });
  }

  private fail(fallback: string, err: unknown, dualControl = false): void {
    showActionError(this.snackBar, fallback, err, dualControl ? APPROVER_TOKEN_CONSUMED : '');
    this.cdr.markForCheck();
  }
}
