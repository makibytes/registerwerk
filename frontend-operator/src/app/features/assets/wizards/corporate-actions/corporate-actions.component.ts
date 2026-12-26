import {
  ChangeDetectionStrategy, ChangeDetectorRef, Component, Input, OnInit, inject
} from '@angular/core';
import { downloadBlob } from '@registerwerk/ui';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { DatePipe, DecimalPipe } from '@angular/common';
import { CorporateActionsService } from '../../../../core/api/corporate-actions.service';
import { BondService } from '../../../../core/api/bond.service';
import { AssetBondTerms, CorporateAction, HeldEntitlement } from '../../../../core/models';
import {
  PartialRedemptionDialogComponent, PartialRedemptionDialogData, PartialRedemptionProposal,
} from './partial-redemption-dialog.component';
import { StepUpDialogComponent } from '../../../../shared/components/step-up/step-up-dialog.component';

/**
 * Operator view of the corporate-action lifecycle for one asset (coupon, dividend, split,
 * redemption, call, …). COUPON/REDEMPTION are still announced automatically by the backend's
 * scheduled jobs; DIVIDEND/SPLIT/CALL arrive here PROPOSED by the issuer and need an operator's
 * approve/reject before they join the same pipeline.
 *
 * Settlement approval is now a two-party, cross-org control (issuer attestation, then one
 * operator confirmation) instead of the old same-org 2x-operator dual control — this screen shows
 * both halves' progress and, if an issuer never attests, an audited operator override. Only
 * `mark-settled` (the manual fallback for standards/types with no automated on-chain adapter,
 * e.g. SPLIT) and `cancel` still require a second approver — they are the actions where a
 * free-text claim becomes register truth with no counterparty on the other side.
 */
@Component({
  selector: 'app-corporate-actions',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatIconModule, MatDialogModule, MatTooltipModule, DatePipe, DecimalPipe],
  template: `
    <div class="ca-shell">
      <div class="ca-header">
        <h3 class="ca-title">Corporate actions</h3>
        <div class="row-actions">
          @if (paymentDates.length > 0) {
            <button type="button" mat-stroked-button color="primary" [disabled]="busy.has(assetId)"
                    matTooltip="Repay part of the nominal of every unit on a coupon date"
                    (click)="proposePartialRedemption()">
              <mat-icon>call_split</mat-icon> Partial redemption
            </button>
          }
          <button type="button" mat-stroked-button (click)="load()">
            <mat-icon>refresh</mat-icon> Refresh
          </button>
        </div>
      </div>

      @if (loading) {
        <p class="dimmed" style="text-align:center;padding:24px">Loading…</p>
      } @else if (actions.length === 0) {
        <div class="empty-state">
          <mat-icon class="empty-icon">event_available</mat-icon>
          <p>No corporate actions for this asset yet.</p>
        </div>
      } @else {
        <div class="ca-table">
          <div class="ca-row header">
            <span>Type</span>
            <span>Status</span>
            <span>Announced / record / payment</span>
            <span class="right">Amount / unit</span>
            <span>Settlement progress</span>
            <span></span>
          </div>

          @for (a of actions; track a.id) {
            <div class="ca-row">
              <span class="type-badge">{{ a.actionType.replace('_', ' ') }}</span>
              <span class="status-badge" [class]="a.status.toLowerCase()"
                    [matTooltip]="a.status === 'SNAPSHOT_BLOCKED' ? (a.snapshotBlockedReason ?? '') : ''">{{ a.status.replace('_', ' ') }}</span>
              <span class="dimmed">
                {{ a.announcementDate ? (a.announcementDate | date:'dd MMM') : '—' }} /
                {{ a.recordDate ? (a.recordDate | date:'dd MMM') : '—' }} /
                {{ a.paymentDate ? (a.paymentDate | date:'dd MMM yyyy') : '—' }}
                @if (a.heldOutstanding) {
                  <span class="status-badge snapshot_blocked"
                        matTooltip="Settled, but nominee-pool entitlements are held unresolved (PARK-T2-18) — the action stays open.">held entitlements outstanding</span>
                }
                @if (a.roundingResidual != null && a.roundingResidual !== 0) {
                  <span class="mono" matTooltip="Unrounded minus rounded total (entitlements are rounded per holder to the currency's minor unit).">
                    Δ {{ a.roundingResidual | number:'1.0-8' }}
                  </span>
                }
              </span>
              <span class="right mono">
                {{ a.amountPerUnit != null ? (a.amountPerUnit | number:'1.0-8') + ' ' + (a.currency ?? '') : '—' }}
              </span>
              <span class="dimmed">{{ progressLabel(a) }}</span>
              <div class="row-actions">
                @if (a.status === 'PROPOSED') {
                  <button type="button" mat-stroked-button color="primary" [disabled]="busy.has(a.id)"
                          matTooltip="Approve — joins the register pipeline as ANNOUNCED"
                          (click)="approveProposal(a)">
                    <mat-icon>check_circle</mat-icon> Approve
                  </button>
                  <button type="button" mat-stroked-button color="warn" [disabled]="busy.has(a.id)"
                          matTooltip="Reject — terminal, a fresh proposal is needed"
                          (click)="rejectProposal(a)">
                    <mat-icon>cancel</mat-icon> Reject
                  </button>
                }
                @if (isPreSettlement(a)) {
                  @if (a.status === 'COMPUTED') {
                    @if (!a.issuerAttestedAt) {
                      <button type="button" mat-stroked-button [disabled]="busy.has(a.id)"
                              matTooltip="Audited escape hatch for an issuer who never logs in to attest; binds the computed amounts (digest)"
                              (click)="overrideAttestation(a)">
                        <mat-icon>person_off</mat-icon> Override attestation
                      </button>
                    } @else if (!a.dualControlApproverId) {
                      <button type="button" mat-stroked-button color="warn" [disabled]="busy.has(a.id)"
                              matTooltip="Requires step-up authentication; confirms the computed amounts the issuer attested"
                              (click)="confirmSettlement(a)">
                        <mat-icon>gavel</mat-icon> Confirm settlement
                      </button>
                    }
                  } @else {
                    <span class="dimmed small"
                          matTooltip="The issuer attestation and the operator confirmation cover the computed amounts, so they open once the entitlements are COMPUTED.">
                      sign-off opens once COMPUTED
                    </span>
                  }
                  <button type="button" mat-icon-button matTooltip="Cancel this corporate action" [disabled]="busy.has(a.id)"
                          (click)="cancel(a)">
                    <mat-icon>block</mat-icon>
                  </button>
                }
                @if (a.status === 'AWAITING_SETTLEMENT') {
                  <button type="button" mat-stroked-button color="warn" [disabled]="busy.has(a.id)"
                          matTooltip="Manual settlement fallback — requires step-up auth + a second approver (Vieraugenprinzip)"
                          (click)="markSettled(a)">
                    <mat-icon>edit_note</mat-icon> Mark settled
                  </button>
                }
                @if (a.status === 'SETTLED' || a.status === 'CLOSED') {
                  <button type="button" mat-icon-button matTooltip="Download confirmation (PDF)" (click)="downloadConfirmation(a)">
                    <mat-icon>picture_as_pdf</mat-icon>
                  </button>
                  <button type="button" mat-icon-button matTooltip="Download ISO 20022-shaped confirmation (XML)"
                          (click)="downloadIso20022Confirmation(a)">
                    <mat-icon>code</mat-icon>
                  </button>
                }
              </div>
            </div>
          }
        </div>
      }

      @if (held.length > 0) {
        <h4 class="held-title">Held payouts</h4>
        <p class="dimmed small">
          Settlement held these back because the holder failed the eligibility checks. Pay them once the block is lifted,
          then record the payment here.
        </p>
        <div class="ca-table">
          @for (h of held; track h.entryId) {
            <div class="held-row">
              <span class="type-badge">{{ h.actionType.replace('_', ' ') }}</span>
              <span>{{ h.investorName || h.investorId }}<br><span class="dimmed small mono">{{ h.walletAddress }}</span></span>
              <span class="right mono">{{ h.amount | number:'1.2-8' }} {{ h.currency ?? '' }}</span>
              <span class="dimmed small">
                @if (h.stillBlockedBy.length) { Still blocked: the entity {{ h.stillBlockedBy.join('; ') }} }
                @else { Was held: {{ h.heldReason }} }
              </span>
              <div class="row-actions">
                <button type="button" mat-stroked-button color="primary"
                        [disabled]="h.stillBlockedBy.length > 0 || busy.has(h.entryId)"
                        matTooltip="Requires step-up authentication and a second approver"
                        (click)="payHeld(h)">
                  <mat-icon>payments</mat-icon> Record payment
                </button>
              </div>
            </div>
          }
        </div>
      }
    </div>
  `,
  styles: [`
    :host { display: block; }
    .ca-shell { padding: 1.5rem 0; }
    .ca-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 1.25rem; }
    .ca-title { font-size: 1rem; font-weight: 700; margin: 0; }
    .empty-state { display: flex; flex-direction: column; align-items: center; padding: 3rem 0; color: var(--rw-text-secondary); }
    .empty-icon { font-size: 2.5rem; height: 2.5rem; width: 2.5rem; margin-bottom: .75rem; opacity: .6; }
    .dimmed { color: var(--rw-text-secondary); }
    .small { font-size: .75rem; }
    .mono { font-family: 'IBM Plex Mono', monospace; }
    .right { text-align: right; }

    .ca-table { display: flex; flex-direction: column; }
    .ca-row {
      display: grid;
      grid-template-columns: 130px 150px 120px 140px 1fr 220px;
      gap: .5rem;
      align-items: center;
      padding: .625rem .5rem;
      border-bottom: 1px solid var(--rw-border);
      font-size: .8125rem;
    }
    .ca-row.header {
      font-size: .6875rem;
      letter-spacing: .06em;
      text-transform: uppercase;
      color: var(--rw-text-muted);
    }

    .type-badge {
      font-family: 'IBM Plex Mono', monospace;
      font-size: .6875rem;
      font-weight: 700;
      letter-spacing: .04em;
    }

    .status-badge {
      display: inline-flex;
      align-items: center;
      padding: .125rem .5rem;
      border-radius: 3px;
      font-size: .6875rem;
      font-weight: 700;
      width: fit-content;
    }
    .status-badge.proposed { background: var(--rw-draft-bg); color: var(--rw-draft-fg); }
    .status-badge.announced, .status-badge.record_date_set, .status-badge.computed {
      background: var(--rw-neutral-bg); color: var(--rw-neutral-fg);
    }
    .status-badge.awaiting_settlement { background: var(--rw-pending-bg); color: var(--rw-pending-fg); }
    .status-badge.settled, .status-badge.closed { background: var(--rw-approved-bg); color: var(--rw-approved-fg); }
    .status-badge.cancelled, .status-badge.rejected, .status-badge.snapshot_blocked {
      background: var(--rw-rejected-bg); color: var(--rw-rejected-fg);
    }

    .row-actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: .375rem; }
    .held-title { font-size: .875rem; font-weight: 700; margin: 1.5rem 0 .25rem; }
    .held-row {
      display: grid;
      grid-template-columns: 130px 1.2fr 140px 1.5fr 190px;
      gap: .5rem;
      align-items: center;
      padding: .625rem .5rem;
      border-bottom: 1px solid var(--rw-border);
      font-size: .8125rem;
    }
  `],
})
export class CorporateActionsComponent implements OnInit {
  @Input() assetId!: string;

  private readonly corporateActionsService = inject(CorporateActionsService);
  private readonly bondService = inject(BondService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  actions: CorporateAction[] = [];
  held: HeldEntitlement[] = [];
  loading = false;
  busy = new Set<string>();
  /** The coupon dates a partial redemption can be paid on; empty when the asset is no active bond. */
  paymentDates: string[] = [];
  private terms: AssetBondTerms | null = null;

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading = true;
    this.loadRepaymentDates();
    this.corporateActionsService.listHeldEntitlements(this.assetId).subscribe({
      next: (held) => { this.held = held; this.cdr.markForCheck(); },
      // The global error handler reports it; the actions above stay usable.
      error: () => { this.held = []; this.cdr.markForCheck(); },
    });
    this.corporateActionsService.listForAsset(this.assetId).subscribe({
      next: (actions) => {
        this.actions = actions;
        this.loading = false;
        this.cdr.markForCheck();
      },
      error: () => {
        this.loading = false;
        this.cdr.markForCheck();
      },
    });
  }

  private loadRepaymentDates(): void {
    this.bondService.getBondTerms(this.assetId).subscribe({
      next: (terms) => {
        this.terms = terms;
        if (terms?.bondStatus !== 'ACTIVE') {
          this.paymentDates = [];
          this.cdr.markForCheck();
          return;
        }
        this.bondService.getCouponSchedule(this.assetId).subscribe({
          next: (rows) => {
            this.paymentDates = rows
              .filter((r) => r.couponStatus === 'SCHEDULED' && (!r.periodEnd || r.periodEnd < terms.maturityDate))
              .map((r) => r.paymentDate);
            this.cdr.markForCheck();
          },
          error: () => { this.paymentDates = []; this.cdr.markForCheck(); },
        });
      },
      error: () => { this.paymentDates = []; this.cdr.markForCheck(); },
    });
  }

  proposePartialRedemption(): void {
    const terms = this.terms;
    if (!terms) return;
    const data: PartialRedemptionDialogData = {
      outstandingNominal: terms.outstandingNominal ?? terms.faceValue,
      currency: terms.currencyIso,
      paymentDates: this.paymentDates,
    };
    this.dialog.open(PartialRedemptionDialogComponent, { data, width: '480px', maxWidth: '95vw' })
      .afterClosed().subscribe((proposal?: PartialRedemptionProposal) => {
        if (!proposal) return;
        this.withStepUp('Propose a partial redemption', 'CORPORATE_ACTION_PARTIAL_REDEMPTION', (token) => {
          this.busy.add(this.assetId);
          this.corporateActionsService.proposePartialRedemption({ assetId: this.assetId, ...proposal }, token).subscribe({
            next: () => {
              this.snackBar.open('Partial redemption proposed. A second registry admin has to approve it.', 'Dismiss',
                { duration: 6000 });
              this.busy.delete(this.assetId);
              this.load();
            },
            error: (err) => this.onActionError(this.assetId, err, 'Failed to propose the partial redemption.'),
          });
        });
      });
  }

  /** Non-terminal, past the proposal stage — where the two-party settlement control applies. */
  isPreSettlement(a: CorporateAction): boolean {
    return a.status === 'ANNOUNCED' || a.status === 'SNAPSHOT_BLOCKED'
      || a.status === 'RECORD_DATE_SET' || a.status === 'COMPUTED';
  }

  progressLabel(a: CorporateAction): string {
    switch (a.status) {
      case 'PROPOSED': return 'Awaiting operator review';
      case 'REJECTED': return 'Rejected — propose again';
      case 'CANCELLED': return 'Cancelled';
      case 'SNAPSHOT_BLOCKED':
        return 'Snapshot refused — register not reconciled (retried daily)';
      case 'SETTLED':
      case 'CLOSED':
        return a.settlementTxHash ? `${a.settlementTxHash.slice(0, 10)}…` : 'off-chain';
      default:
        if (!a.issuerAttestedAt) return 'Awaiting issuer attestation';
        if (!a.dualControlApproverId) return 'Issuer attested — awaiting operator confirmation';
        return 'Both parties signed off — awaiting settlement dispatch';
    }
  }

  private withStepUp(reason: string, action: string, onToken: (stepUpToken: string) => void): void {
    const dialogRef = this.dialog.open(StepUpDialogComponent, {
      data: { requireDualControl: false, reason, action },
      width: '500px',
      disableClose: true,
    });
    dialogRef.afterClosed().subscribe((result) => {
      if (!result) return; // cancelled
      onToken(result.stepUpToken);
    });
  }

  approveProposal(a: CorporateAction): void {
    this.withStepUp(`Approve issuer-proposed ${a.actionType} (${a.id})`, 'CORPORATE_ACTION_PROPOSAL_REVIEW', (token) => {
      this.busy.add(a.id);
      this.corporateActionsService.approveProposal(a.id, token).subscribe({
        next: () => { this.snackBar.open('Proposal approved.', 'Dismiss', { duration: 5000 }); this.busy.delete(a.id); this.load(); },
        error: (err) => this.onActionError(a.id, err, 'Failed to approve the proposal.'),
      });
    });
  }

  rejectProposal(a: CorporateAction): void {
    const reason = prompt('Rejection reason (required for audit trail):');
    if (!reason) return;
    this.withStepUp(`Reject issuer-proposed ${a.actionType} (${a.id})`, 'CORPORATE_ACTION_PROPOSAL_REVIEW', (token) => {
      this.busy.add(a.id);
      this.corporateActionsService.rejectProposal(a.id, reason, token).subscribe({
        next: () => { this.snackBar.open('Proposal rejected.', 'Dismiss', { duration: 5000 }); this.busy.delete(a.id); this.load(); },
        error: (err) => this.onActionError(a.id, err, 'Failed to reject the proposal.'),
      });
    });
  }

  confirmSettlement(a: CorporateAction): void {
    this.withStepUp(`Confirm settlement of ${a.actionType} corporate action (${a.id})`, 'CORPORATE_ACTION_SETTLEMENT_CONFIRMATION', (token) => {
      this.busy.add(a.id);
      this.corporateActionsService.confirmSettlement(a.id, token, a.payoutDigest).subscribe({
        next: () => { this.snackBar.open('Settlement confirmed.', 'Dismiss', { duration: 6000 }); this.busy.delete(a.id); this.load(); },
        error: (err) => this.onActionError(a.id, err, 'Failed to confirm settlement. Check step-up authentication.'),
      });
    });
  }

  overrideAttestation(a: CorporateAction): void {
    const reason = prompt('Reason the issuer could not attest themselves (required for audit trail):');
    if (!reason) return;
    this.withStepUp(`Override issuer attestation for ${a.actionType} (${a.id})`, 'CORPORATE_ACTION_ATTESTATION_OVERRIDE', (token) => {
      this.busy.add(a.id);
      this.corporateActionsService.overrideAttestation(a.id, reason, token).subscribe({
        next: () => { this.snackBar.open('Attestation overridden.', 'Dismiss', { duration: 6000 }); this.busy.delete(a.id); this.load(); },
        error: (err) => this.onActionError(a.id, err, 'Failed to override the attestation.'),
      });
    });
  }

  markSettled(a: CorporateAction): void {
    const reference = prompt('Settlement reference (bank transfer id, manual tx hash, etc. — required for audit trail):');
    if (!reference) return;
    const dialogRef = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Manually mark ${a.actionType} corporate action (${a.id}) as settled`,
        action: 'CORPORATE_ACTION_MANUAL_SETTLEMENT',
        target: `POST /api/v1/corporate-actions/${a.id}/mark-settled`,
        targetBody: { reference },
      },
      width: '500px',
      disableClose: true,
    });
    dialogRef.afterClosed().subscribe((result) => {
      if (!result) return;
      this.busy.add(a.id);
      this.corporateActionsService.markSettled(a.id, reference, result.stepUpToken, result.dualControlToken).subscribe({
        next: () => { this.snackBar.open('Marked settled.', 'Dismiss', { duration: 6000 }); this.busy.delete(a.id); this.load(); },
        error: (err) => this.onActionError(a.id, err, 'Failed to mark settled. Check step-up authentication.'),
      });
    });
  }

  cancel(a: CorporateAction): void {
    const reason = prompt('Cancellation reason (required for audit trail):');
    if (!reason) return;
    const dialogRef = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Cancel ${a.actionType} corporate action (${a.id})`,
        action: 'CORPORATE_ACTION_CANCELLATION',
        target: `POST /api/v1/corporate-actions/${a.id}/cancel`,
        targetBody: { reason },
      },
      width: '500px',
      disableClose: true,
    });
    dialogRef.afterClosed().subscribe((result) => {
      if (!result) return;
      this.busy.add(a.id);
      this.corporateActionsService.cancel(a.id, reason, result.stepUpToken, result.dualControlToken).subscribe({
        next: () => { this.snackBar.open('Corporate action cancelled.', 'Dismiss', { duration: 6000 }); this.busy.delete(a.id); this.load(); },
        error: (err) => this.onActionError(a.id, err, 'Failed to cancel. Check step-up authentication.'),
      });
    });
  }

  payHeld(h: HeldEntitlement): void {
    const reference = prompt('Payment reference of the transfer to this holder (required for audit trail):');
    if (!reference) return;
    this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Record the held ${h.actionType} payment to ${h.investorName || h.investorId}`,
        action: 'CORPORATE_ACTION_HELD_PAYOUT',
        target: `POST /api/v1/corporate-actions/${h.corporateActionId}/held-entitlements/${h.entryId}/pay`,
        targetBody: { reference },
      },
      width: '500px',
      disableClose: true,
    }).afterClosed().subscribe((result) => {
      if (!result) return;
      this.busy.add(h.entryId);
      this.corporateActionsService.payHeldEntitlement(h.corporateActionId, h.entryId, reference,
        result.stepUpToken, result.dualControlToken).subscribe({
        next: () => {
          this.snackBar.open('Payment recorded.', 'Dismiss', { duration: 6000 });
          this.busy.delete(h.entryId);
          this.load();
        },
        error: (err) => this.onActionError(h.entryId, err, 'Failed to record the payment.'),
      });
    });
  }

  downloadConfirmation(action: CorporateAction): void {
    this.corporateActionsService.downloadConfirmation(action.id).subscribe({
      next: (pdf) => this.triggerDownload(pdf, `confirmation-${action.id}.pdf`),
      error: () => this.snackBar.open('Failed to generate the confirmation.', 'Dismiss', { duration: 4000 }),
    });
  }

  downloadIso20022Confirmation(action: CorporateAction): void {
    this.corporateActionsService.downloadIso20022Confirmation(action.id).subscribe({
      next: (xml) => this.triggerDownload(xml, `confirmation-${action.id}.xml`),
      error: () => this.snackBar.open('Failed to generate the ISO 20022 confirmation.', 'Dismiss', { duration: 4000 }),
    });
  }

  private onActionError(id: string, err: unknown, fallback: string): void {
    const message = (err as { error?: { message?: string } })?.error?.message ?? fallback;
    this.snackBar.open(message, 'Dismiss', { duration: 8000 });
    this.busy.delete(id);
    this.cdr.markForCheck();
  }

  private triggerDownload(blob: Blob, filename: string): void {
    downloadBlob(blob, filename);
  }
}
