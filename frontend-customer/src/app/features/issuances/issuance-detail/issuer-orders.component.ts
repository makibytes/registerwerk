import { ChangeDetectorRef, Component, OnDestroy, OnInit, inject, input } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Observable, map, of, switchMap } from 'rxjs';
import { ApprovalFlowError, ApprovalRequestSession, CreateApprovalRequest, StatusBadgeComponent } from '@registerwerk/ui';
import { ApprovalQueueService } from '../../../core/api/approval-queue.service';
import { IssuanceService } from '../../../core/api/issuance.service';
import { SubscriptionOrderService } from '../../../core/api/subscription-order.service';
import { SubscriptionOrder } from '../../../core/models';
import { nominalValue } from '../../../core/units.util';
import { ApprovalRequestBoxComponent } from '../../../shared/components/approval/approval-request-box.component';
import { AddressComponent } from '../../../shared/components/address.component';

type Action = 'allocate' | 'reject' | 'payment' | 'release' | 'settle';

/**
 * The issuer's side of the primary market for one issuance: investors' subscription orders, allocation (in
 * whole units), payment confirmation, and settlement, which enters the position on the register and mints the
 * units. Payment confirmation and release need the user's own step-up; settlement also needs a second approver
 * from the operator, filed and claimed through the approval queue exactly like the other issuer token actions.
 */
@Component({
  selector: 'app-issuer-orders',
  standalone: true,
  imports: [
    CommonModule, FormsModule, MatButtonModule, MatCardModule, MatFormFieldModule, MatIconModule, MatInputModule,
    MatProgressSpinnerModule, MatTooltipModule, StatusBadgeComponent, AddressComponent, ApprovalRequestBoxComponent,
  ],
  template: `
    <mat-card class="orders-card" data-testid="issuer-orders">
      <mat-card-header>
        <mat-card-title>Subscription orders</mat-card-title>
        <mat-card-subtitle>
          Allocate investors' orders in whole units, confirm their payment and settle: settling enters the
          position on the register and mints the units, and needs a second approver from the operator.
        </mat-card-subtitle>
      </mat-card-header>
      <mat-card-content>
        @if (loading) {
          <mat-spinner diameter="28"></mat-spinner>
        } @else if (loadError) {
          <div class="state" role="alert">
            Orders could not be loaded. <button mat-button type="button" (click)="load()">Retry</button>
          </div>
        } @else if (orders.length === 0) {
          <div class="state">No orders yet. Investors subscribe from <em>My Investments → Orders</em>.</div>
        } @else {
          <div class="table-wrap">
            <table class="orders">
              <thead>
                <tr>
                  <th>Investor</th><th>Wallet</th><th class="num">Requested</th><th class="num">Allocated</th>
                  <th class="num">Amount due</th><th>Status</th><th></th>
                </tr>
              </thead>
              <tbody>
                @for (o of orders; track o.id) {
                  <tr [class.active]="active?.order?.id === o.id">
                    <td>{{ o.investorName ?? (o.investorEntityId | slice:0:8) }}</td>
                    <td><app-address [address]="o.walletAddress" /></td>
                    <td class="num">{{ o.requestedAmount | number:'1.0-2' }}</td>
                    <td class="num">{{ o.allocatedAmount !== null ? (o.allocatedAmount | number:'1.0-2') : '—' }}</td>
                    <td class="num">
                      @if (o.amountDue !== null) { {{ o.amountDue | number:'1.2-2' }} {{ o.paymentCurrency }} } @else { — }
                      @if (o.refundDue && o.refundDue > 0) {
                        <div class="refund">refund {{ o.refundDue | number:'1.2-2' }}</div>
                      }
                    </td>
                    <td><app-status-badge [status]="o.status"></app-status-badge></td>
                    <td class="actions">
                      @switch (o.status) {
                        @case ('SUBMITTED') {
                          <button mat-stroked-button type="button" (click)="open('allocate', o)">Allocate</button>
                          <button mat-button color="warn" type="button" (click)="open('reject', o)">Reject</button>
                        }
                        @case ('ALLOCATED') {
                          @if (o.acceptedAt) {
                            <button mat-stroked-button type="button" (click)="open('payment', o)">Confirm payment</button>
                          } @else {
                            <span class="note">Waiting for the investor to accept</span>
                          }
                          <button mat-button color="warn" type="button" (click)="open('release', o)">Release</button>
                        }
                        @case ('PAYMENT_CONFIRMED') {
                          <button mat-flat-button color="primary" type="button" (click)="open('settle', o)">Settle…</button>
                        }
                        @case ('SETTLEMENT_FAILED') {
                          <button mat-flat-button color="primary" type="button" (click)="open('settle', o)"
                                  [matTooltip]="o.settlementFailureReason ?? 'The mint did not happen'">Settle again…</button>
                        }
                        @case ('SETTLEMENT_PENDING') {
                          <span class="note">Mint submitted; settled once it is final and indexed</span>
                        }
                      }
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }

        @if (active; as a) {
          <div class="panel" role="group" [attr.aria-label]="title(a.kind)">
            <h3>{{ title(a.kind) }} · {{ a.order.investorName ?? (a.order.investorEntityId | slice:0:8) }}</h3>

            @switch (a.kind) {
              @case ('allocate') {
                <p class="hint">
                  Requested {{ a.order.requestedAmount | number:'1.0-2' }} units. The amount due is the units times the
                  value of one unit{{ unitValue() ? ' (' + unitValue() + ' ' + unitCurrency() + ')' : '' }} times the issue price.
                </p>
                <mat-form-field appearance="outline">
                  <mat-label>Units to allocate</mat-label>
                  <input matInput type="number" min="1" step="1" [(ngModel)]="units" name="units" />
                  @if (dueEstimate !== null) { <mat-hint>≈ {{ dueEstimate | number:'1.2-2' }} {{ unitCurrency() }} due</mat-hint> }
                </mat-form-field>
              }
              @case ('reject') {
                <mat-form-field appearance="outline">
                  <mat-label>Reason</mat-label>
                  <input matInput [(ngModel)]="reason" name="reason" />
                </mat-form-field>
              }
              @case ('payment') {
                <p class="hint">
                  Amount due {{ a.order.amountDue | number:'1.2-2' }} {{ a.order.paymentCurrency }}. Confirming less is
                  refused; confirming more records the difference as a refund.
                </p>
                <div class="row">
                  <mat-form-field appearance="outline">
                    <mat-label>Amount received</mat-label>
                    <input matInput type="number" min="0" step="0.01" [(ngModel)]="paidAmount" name="paid" />
                  </mat-form-field>
                  <mat-form-field appearance="outline">
                    <mat-label>Payment reference</mat-label>
                    <input matInput [(ngModel)]="paymentReference" name="ref" />
                  </mat-form-field>
                  <mat-form-field appearance="outline">
                    <mat-label>Value date</mat-label>
                    <input matInput type="date" [(ngModel)]="valueDate" name="vd" />
                  </mat-form-field>
                </div>
              }
              @case ('release') {
                <mat-form-field appearance="outline">
                  <mat-label>Reason</mat-label>
                  <input matInput [(ngModel)]="reason" name="reason" />
                  <mat-hint>Gives the allocation back; a paid order is marked for refund</mat-hint>
                </mat-form-field>
              }
              @case ('settle') {
                <p class="hint">
                  Settling enters {{ a.order.allocatedAmount | number:'1.0-2' }} units for
                  {{ a.order.investorName ?? 'the investor' }} on the register and mints them. A second approver from the
                  operator must approve exactly this request first.
                </p>
              }
            }

            @if (needsStepUp(a.kind)) {
              <mat-form-field appearance="outline">
                <mat-label>Authenticator code</mat-label>
                <input matInput [(ngModel)]="totp" name="totp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" />
                <mat-hint>Built-in sign-in only. With Microsoft sign-in you are asked to re-authenticate instead.</mat-hint>
              </mat-form-field>
            }

            @if (a.kind === 'settle') {
              <app-approval-request-box [session]="settleSession" [request]="settleRequest()" />
            }

            <div class="panel-actions">
              <button mat-flat-button color="primary" type="button" [disabled]="!canSubmit() || busy" (click)="submit()">
                {{ busy ? 'Working…' : title(a.kind) }}
              </button>
              <button mat-button type="button" [disabled]="busy" (click)="close()">Cancel</button>
            </div>
          </div>
        }
      </mat-card-content>
    </mat-card>
  `,
  styles: [`
    .orders-card { margin-top: 16px; }
    .table-wrap { overflow-x: auto; }
    table.orders { width: 100%; border-collapse: collapse; min-width: 760px; }
    table.orders th, table.orders td { text-align: left; padding: 8px 10px; border-bottom: 1px solid var(--rw-border); font-size: 13px; }
    table.orders th { color: var(--rw-text-secondary); font-weight: 600; }
    table.orders .num { text-align: right; font-variant-numeric: tabular-nums; }
    table.orders tr.active { background: var(--rw-surface-soft); }
    .actions { display: flex; gap: 6px; justify-content: flex-end; align-items: center; flex-wrap: wrap; }
    .note { font-size: 12px; color: var(--rw-text-secondary); max-width: 240px; text-align: right; }
    .refund { font-size: 11px; color: var(--rw-text-secondary); }
    .state { padding: 16px 0; color: var(--rw-text-secondary); }
    .panel { margin-top: 16px; padding: 14px 16px; border: 1px solid var(--rw-border); border-left: 3px solid var(--rw-accent);
             border-radius: 6px; display: flex; flex-direction: column; gap: 8px; max-width: 720px; }
    .panel h3 { margin: 0; font-size: 14px; }
    .panel .row { display: flex; gap: 12px; flex-wrap: wrap; }
    .panel .row mat-form-field { flex: 1; min-width: 180px; }
    .hint { margin: 0; font-size: 12px; color: var(--rw-text-secondary); }
    .panel-actions { display: flex; gap: 8px; }
  `],
})
export class IssuerOrdersComponent implements OnInit, OnDestroy {
  /** The issuance whose orders are shown. */
  readonly assetId = input.required<string>();
  /** Value of one unit and its currency (bond face value, else denomination); null when the asset has none. */
  readonly unitValue = input<number | null>(null);
  readonly unitCurrency = input<string | null>(null);

  private readonly cdr = inject(ChangeDetectorRef);
  private readonly orderService = inject(SubscriptionOrderService);
  private readonly issuanceService = inject(IssuanceService);
  private readonly approvalQueue = inject(ApprovalQueueService);
  private readonly snackBar = inject(MatSnackBar);

  orders: SubscriptionOrder[] = [];
  loading = true;
  loadError = false;
  busy = false;
  active: { kind: Action; order: SubscriptionOrder } | null = null;

  units: number | null = null;
  reason = '';
  paidAmount: number | null = null;
  paymentReference = '';
  valueDate = '';
  totp = '';

  readonly settleSession = new ApprovalRequestSession(this.approvalQueue, () => this.cdr.markForCheck());
  private settleRequestCache: { key: string; request: CreateApprovalRequest | null } | null = null;

  /** Rough amount due for the units typed in the allocation form (issue price not included). */
  get dueEstimate(): number | null {
    return this.units && this.unitCurrency() ? nominalValue(this.units, this.unitValue()) : null;
  }

  ngOnInit(): void {
    this.load();
  }

  ngOnDestroy(): void {
    this.settleSession.destroy();
  }

  load(): void {
    this.loading = true;
    this.loadError = false;
    this.orderService.listForAsset(this.assetId()).subscribe({
      next: page => { this.orders = page.content; this.loading = false; this.cdr.markForCheck(); },
      error: () => { this.loadError = true; this.loading = false; this.cdr.markForCheck(); },
    });
  }

  title(kind: Action): string {
    switch (kind) {
      case 'allocate': return 'Allocate';
      case 'reject': return 'Reject order';
      case 'payment': return 'Confirm payment';
      case 'release': return 'Release allocation';
      case 'settle': return 'Settle';
    }
  }

  needsStepUp(kind: Action): boolean {
    return kind === 'payment' || kind === 'release' || kind === 'settle';
  }

  open(kind: Action, order: SubscriptionOrder): void {
    this.settleSession.reset();
    this.active = { kind, order };
    this.units = order.requestedAmount;
    this.reason = '';
    this.paidAmount = order.amountDue;
    this.paymentReference = '';
    this.valueDate = '';
    this.totp = '';
    this.cdr.markForCheck();
  }

  close(): void {
    this.settleSession.cancel();
    this.active = null;
    this.cdr.markForCheck();
  }

  /** The exact call the second approver reviews and the approval is bound to; memoised for the box's input. */
  settleRequest(): CreateApprovalRequest | null {
    const a = this.active;
    const request: CreateApprovalRequest | null = a?.kind === 'settle'
      ? { action: 'SUBSCRIPTION_SETTLE', method: 'POST', path: `/api/v1/orders/${a.order.id}/settle`, body: {} }
      : null;
    const key = JSON.stringify(request);
    if (this.settleRequestCache?.key === key) return this.settleRequestCache.request;
    this.settleRequestCache = { key, request };
    return request;
  }

  canSubmit(): boolean {
    const a = this.active;
    if (!a) return false;
    switch (a.kind) {
      case 'allocate':
        return !!this.units && Number.isSafeInteger(this.units) && this.units > 0 && this.units <= a.order.requestedAmount;
      case 'reject':
      case 'release':
        return this.reason.trim().length > 0;
      case 'payment':
        return !!this.paidAmount && this.paidAmount > 0 && this.paymentReference.trim().length > 0;
      case 'settle':
        return this.settleSession.phase === 'approved';
    }
  }

  submit(): void {
    const a = this.active;
    if (!a || !this.canSubmit() || this.busy) return;
    this.busy = true;
    this.cdr.markForCheck();
    this.run(a).subscribe({
      next: () => {
        this.snackBar.open(`${this.title(a.kind)}: done.`, 'Close', { duration: 4000 });
        this.busy = false;
        this.active = null;
        this.settleSession.reset();
        this.load();
      },
      error: (err: unknown) => {
        this.snackBar.open(this.failure(err), 'Close', { duration: 8000 });
        // The approval is single use and spent by the attempt, win or lose.
        if (a.kind === 'settle') this.settleSession.reset();
        this.busy = false;
        this.cdr.markForCheck();
      },
    });
  }

  private run(a: { kind: Action; order: SubscriptionOrder }): Observable<unknown> {
    const id = a.order.id;
    switch (a.kind) {
      case 'allocate': return this.orderService.allocate(id, this.units!);
      case 'reject': return this.orderService.reject(id, this.reason.trim());
      case 'payment':
        return this.stepUp().pipe(switchMap(token => this.orderService.confirmPayment(id, {
          paidAmount: this.paidAmount!, paymentReference: this.paymentReference.trim(),
          ...(this.valueDate ? { valueDate: this.valueDate } : {}),
        }, token)));
      case 'release':
        return this.stepUp().pipe(switchMap(token => this.orderService.release(id, this.reason.trim(), token)));
      case 'settle':
        // Step-up first: a wrong code must not burn the single-use approval, which is claimed last.
        return this.stepUp().pipe(
          switchMap(stepUpToken => this.settleSession.claim().pipe(
            map(claim => ({ approvalToken: claim.approvalToken, stepUpToken })))),
          switchMap(approval => this.orderService.settle(id, approval)),
        );
    }
  }

  private stepUp(): Observable<string | undefined> {
    const code = this.totp.trim();
    return code ? this.issuanceService.stepUp(code).pipe(map(r => r.stepUpToken)) : of(undefined);
  }

  private failure(err: unknown): string {
    if (err instanceof ApprovalFlowError) return err.message;
    const message = (err as { error?: { message?: string } })?.error?.message;
    return message ?? 'The action failed.';
  }
}
