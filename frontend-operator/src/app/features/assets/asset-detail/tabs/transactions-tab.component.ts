import { ChangeDetectorRef, Component, EventEmitter, Input, OnChanges, Output, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { TransactionService, TxRecord } from '../../../../core/api/transaction.service';
import { TAB_STYLES } from './tab-shared';

@Component({
  selector: 'app-transactions-tab',
  standalone: true,
  imports: [
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTableModule,
    MatTooltipModule,
    DatePipe,
  ],
  styles: [TAB_STYLES, `
    .outcome-badge { font-weight: 600; font-size: 12px; }
  `],
  template: `
    <div class="tab-content">
      <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:16px">
        <strong>Blockchain Transactions</strong>
        <button type="button" mat-stroked-button (click)="loadTxHistory()">
          <mat-icon>refresh</mat-icon> Refresh
        </button>
      </div>
      @if (txHistoryLoading) {
        <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
      } @else if (txHistory.length === 0) {
        <p style="text-align:center;padding:24px;color:var(--rw-text-secondary)">No transactions yet.</p>
      } @else {
        <table mat-table [dataSource]="txHistory" class="full-width-table">
          <ng-container matColumnDef="method">
            <th mat-header-cell *matHeaderCellDef>Method</th>
            <td mat-cell *matCellDef="let tx"><code style="font-size:11px">{{ tx.methodName }}</code></td>
          </ng-container>
          <ng-container matColumnDef="status">
            <th mat-header-cell *matHeaderCellDef>Status</th>
            <td mat-cell *matCellDef="let tx">
              <span [style.color]="tx.status === 'SUCCESS' ? 'var(--rw-text-success)' : (tx.status === 'PENDING' || tx.status === 'TIMEOUT') ? 'var(--rw-text-warning)' : 'var(--rw-text-danger)'"
                    style="font-weight:600;font-size:12px"
                    [matTooltip]="tx.status === 'TIMEOUT' ? 'Not yet mined — may still execute. Not a failure.' : tx.status === 'REPLACED' ? 'Replaced on chain by another transaction at the same nonce.' : ''">
                {{ tx.status === 'TIMEOUT' ? 'AWAITING CHAIN' : tx.status }}
              </span>
            </td>
          </ng-container>
          <!-- Verified outcome of confidential forced ops: a SUCCESS tx may have moved 0
               (all-or-nothing FHE select), so the correction history shows what the
               backend decrypted, not just that the tx did not revert. -->
          <ng-container matColumnDef="outcome">
            <th mat-header-cell *matHeaderCellDef>Outcome</th>
            <td mat-cell *matCellDef="let tx">
              @if (isConfidentialForcedOp(tx)) {
                @switch (tx.executionOutcome) {
                  @case ('EXECUTED') {
                    <span class="outcome-badge" style="color:var(--rw-text-success)">Executed</span>
                  }
                  @case ('NOT_EXECUTED_INSUFFICIENT_BALANCE') {
                    <span class="outcome-badge" style="color:var(--rw-text-danger)"
                          matTooltip="The holder's encrypted balance was below the ordered amount; the contract moved 0.">
                      Not executed — insufficient balance
                    </span>
                  }
                  @case ('UNVERIFIED_DECRYPT_FAILED') {
                    <span class="outcome-badge" style="color:var(--rw-text-warning)"
                          matTooltip="The moved amount could not be decrypted; verify manually.">
                      Unverified — decrypt failed
                    </span>
                  }
                  @case ('UNVERIFIED_INCONSISTENT') {
                    <span class="outcome-badge" style="color:var(--rw-text-warning)"
                          matTooltip="The receipt did not match the ordered correction; verify manually.">
                      Unverified — inconsistent
                    </span>
                  }
                  @default {
                    @if (tx.status === 'SUCCESS') {
                      <span class="outcome-badge" style="color:var(--rw-text-info)">Verifying…</span>
                    } @else { — }
                  }
                }
                @if (canMutate && tx.executionOutcome && tx.executionOutcome !== 'EXECUTED') {
                  <button type="button" mat-button color="primary" (click)="reissueForcedOp(tx)"
                          matTooltip="Prefill the Compliance form with this correction so it can be re-issued with a corrected amount">
                    <mat-icon>replay</mat-icon> Re-issue
                  </button>
                }
              } @else { — }
            </td>
          </ng-container>
          <ng-container matColumnDef="actor">
            <th mat-header-cell *matHeaderCellDef>Actor</th>
            <td mat-cell *matCellDef="let tx">{{ tx.actorName || '—' }}</td>
          </ng-container>
          <ng-container matColumnDef="created">
            <th mat-header-cell *matHeaderCellDef>Submitted</th>
            <td mat-cell *matCellDef="let tx">{{ tx.createdAt | date:'short' }}</td>
          </ng-container>
          <ng-container matColumnDef="block">
            <th mat-header-cell *matHeaderCellDef>Block</th>
            <td mat-cell *matCellDef="let tx">{{ tx.blockNumber ?? '—' }}</td>
          </ng-container>
          <tr mat-header-row *matHeaderRowDef="txColumns"></tr>
          <tr mat-row *matRowDef="let row; columns: txColumns;"></tr>
        </table>
      }
    </div>
  `,
})
export class TransactionsTabComponent implements OnChanges {
  @Input() deploymentId: string | null = null;
  @Input() canMutate = false;
  /** A confidential correction that did not execute is to be issued again. */
  @Output() readonly reissue = new EventEmitter<TxRecord>();

  private readonly txService = inject(TransactionService);
  private readonly cdr = inject(ChangeDetectorRef);

  txHistory: TxRecord[] = [];
  txHistoryLoading = false;
  readonly txColumns = ['method', 'status', 'outcome', 'actor', 'created', 'block'];

  ngOnChanges(): void {
    this.loadTxHistory();
  }

  loadTxHistory(): void {
    const depId = this.deploymentId;
    if (!depId) return;
    this.txHistoryLoading = true;
    this.txService.listTransactions(depId).subscribe({
      next: (page) => { this.txHistory = page.content; this.txHistoryLoading = false; this.cdr.markForCheck(); },
      error: () => { this.txHistoryLoading = false; this.cdr.markForCheck(); },
    });
  }

  isConfidentialForcedOp(tx: TxRecord): boolean {
    return tx.methodName === 'confidentialForcedTransfer' || tx.methodName === 'confidentialForceBurn';
  }

  reissueForcedOp(tx: TxRecord): void {
    this.reissue.emit(tx);
  }
}
