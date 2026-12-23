import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatTableModule } from '@angular/material/table';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import { StatusBadgeComponent } from '@registerwerk/ui';
import { SubscriptionOrderService } from '../../../core/api/subscription-order.service';
import { Offering, SubscriptionOrder } from '../../../core/models';
import { AddressComponent } from '../../../shared/components/address.component';

@Component({
  selector: 'app-orders',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    MatCardModule,
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTableModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    RouterLink,
    StatusBadgeComponent,
    AddressComponent,
  ],
  template: `
    <div class="page-container">
      <div class="page-header">
        <h1>My Orders</h1>
      </div>

      <mat-card class="submit-card">
        <mat-card-header>
          <mat-card-title>Place a Subscription Order</mat-card-title>
        </mat-card-header>
        <mat-card-content>
          @if (offeringsLoading) {
            <mat-spinner diameter="28"></mat-spinner>
          } @else if (offeringsError) {
            <p class="hint" role="alert">
              Offerings could not be loaded.
              <button mat-button type="button" (click)="loadOfferings()">Retry</button>
            </p>
          } @else if (offerings.length === 0) {
            <p class="hint" data-testid="no-offerings">
              Nothing is open to you at the moment. You see offerings from issuers you are connected with:
              <a routerLink="/connections">Connections</a>.
            </p>
          } @else {
            <p class="hint">Offerings open to you, from the issuers you are connected with.</p>
            <div class="submit-form">
              <mat-form-field appearance="outline">
                <mat-label>Offering</mat-label>
                <mat-select [(ngModel)]="form.assetId" (ngModelChange)="offeringChanged()" data-testid="order-offering">
                  @for (o of offerings; track o.assetId) {
                    <mat-option [value]="o.assetId">{{ o.name }} · {{ o.issuerName }}</mat-option>
                  }
                </mat-select>
                @if (selected; as o) { <mat-hint>{{ o.isin || o.assetNumber }}</mat-hint> }
              </mat-form-field>
              <mat-form-field appearance="outline">
                <mat-label>Settlement wallet</mat-label>
                <mat-select [(ngModel)]="form.walletAddress" [disabled]="!selected?.wallets?.length"
                            data-testid="order-wallet">
                  @for (wallet of selected?.wallets ?? []; track wallet) {
                    <mat-option [value]="wallet">{{ wallet }}</mat-option>
                  }
                </mat-select>
                @if (selected && !selected.wallets.length) {
                  <mat-hint>No wallet yet: your company administrator binds one under Company Admin.</mat-hint>
                }
              </mat-form-field>
              <mat-form-field appearance="outline">
                <mat-label>Requested units</mat-label>
                <input matInput type="number" [(ngModel)]="form.requestedAmount" min="0" data-testid="order-amount">
                @if (selected?.minInvestment; as minimum) { <mat-hint>Minimum {{ minimum | number }}</mat-hint> }
              </mat-form-field>
              <button mat-flat-button color="primary" type="button" data-testid="order-submit"
                      [disabled]="submitting || !canSubmit" (click)="submitOrder()">
                <mat-icon>send</mat-icon>
                {{ submitting ? 'Submitting…' : 'Submit Order' }}
              </button>
            </div>
          }
        </mat-card-content>
      </mat-card>

      @if (loading) {
        <div class="loading-overlay"><mat-spinner diameter="48"></mat-spinner></div>
      } @else if (loadError) {
        <div class="content-card load-error" role="alert">
          <mat-icon>error_outline</mat-icon>
          <span>Orders could not be loaded.</span>
          <button mat-stroked-button type="button" (click)="load()">Retry</button>
        </div>
      } @else {
        <mat-card class="table-card">
          <table mat-table [dataSource]="orders" class="mat-elevation-z0">
            <ng-container matColumnDef="assetId">
              <th mat-header-cell *matHeaderCellDef>Asset</th>
              <td mat-cell *matCellDef="let o">
                @if (o.assetName) { {{ o.assetName }} } @else { <code>{{ o.assetId }}</code> }
              </td>
            </ng-container>
            <ng-container matColumnDef="requestedAmount">
              <th mat-header-cell *matHeaderCellDef>Requested</th>
              <td mat-cell *matCellDef="let o">{{ o.requestedAmount | number:'1.0-2' }}</td>
            </ng-container>
            <ng-container matColumnDef="allocatedAmount">
              <th mat-header-cell *matHeaderCellDef>Allocated</th>
              <td mat-cell *matCellDef="let o">{{ o.allocatedAmount !== null ? (o.allocatedAmount | number:'1.0-2') : '—' }}</td>
            </ng-container>
            <ng-container matColumnDef="walletAddress">
              <th mat-header-cell *matHeaderCellDef>Wallet</th>
              <td mat-cell *matCellDef="let o"><app-address [address]="o.walletAddress" /></td>
            </ng-container>
            <ng-container matColumnDef="status">
              <th mat-header-cell *matHeaderCellDef>Status</th>
              <td mat-cell *matCellDef="let o"><app-status-badge [status]="o.status"></app-status-badge></td>
            </ng-container>
            <ng-container matColumnDef="submittedAt">
              <th mat-header-cell *matHeaderCellDef>Submitted</th>
              <td mat-cell *matCellDef="let o">{{ o.submittedAt | date:'medium' }}</td>
            </ng-container>
            <ng-container matColumnDef="actions">
              <th mat-header-cell *matHeaderCellDef></th>
              <td mat-cell *matCellDef="let o" class="actions-cell">
                @if (o.status === 'SUBMITTED') {
                  <button mat-stroked-button type="button" [disabled]="!!actingOn" (click)="cancel(o)">Cancel</button>
                }
                @if (o.status === 'ALLOCATED' && !o.acceptedAt) {
                  <button mat-flat-button color="primary" type="button" [disabled]="!!actingOn" (click)="accept(o)">
                    Accept allocation ({{ o.allocatedAmount | number:'1.0-2' }})
                  </button>
                }
                @if (o.status === 'ALLOCATED' && o.acceptedAt) {
                  <div class="payment-instructions">
                    <strong>Payment due</strong>
                    @if (o.amountDue !== null) {
                      <span>{{ o.amountDue | number:'1.2-2' }} {{ o.paymentCurrency }}</span>
                    } @else {
                      <span>Amount as instructed by your issuer</span>
                    }
                    <span>Reference: <code>{{ paymentReference(o) }}</code></span>
                    @if (o.allocationExpiresAt) {
                      <span>Pay by {{ o.allocationExpiresAt | date:'mediumDate' }}, otherwise the allocation lapses.</span>
                    }
                  </div>
                }
                @if (o.status === 'PAYMENT_CONFIRMED') {
                  <span class="order-note">Payment received — your issuer is entering the position on the register.</span>
                }
                @if (o.status === 'SETTLEMENT_PENDING') {
                  <span class="order-note">Payment received — your units are being issued; the position appears on the register once the issuance is final.</span>
                }
                @if (o.status === 'SETTLEMENT_FAILED') {
                  <span class="order-note warn">Payment received — issuing your units did not succeed. Your issuer has been alerted and will retry or refund you.</span>
                }
                @if (o.status === 'SETTLED') {
                  <span class="order-note">Settled — the position is on the register.
                    @if (o.refundDue && o.refundDue > 0) { A refund of {{ o.refundDue | number:'1.2-2' }} {{ o.paymentCurrency }} is due to you. }
                  </span>
                }
                @if (o.status === 'LAPSED') {
                  <span class="order-note warn">Lapsed — no payment was received within the payment window.</span>
                }
                @if (o.status === 'RELEASED') {
                  <span class="order-note warn" [title]="o.releaseReason ?? ''">Released by the issuer{{ o.releaseReason ? ' — ' + o.releaseReason : '' }}.
                    @if (o.refundDue && o.refundDue > 0) { Your payment of {{ o.refundDue | number:'1.2-2' }} {{ o.paymentCurrency }} will be refunded. }
                  </span>
                }
                @if (o.status === 'REJECTED' && o.rejectionReason) {
                  <span class="rejection-reason" [title]="o.rejectionReason">Rejected — {{ o.rejectionReason }}</span>
                }
              </td>
            </ng-container>

            <tr mat-header-row *matHeaderRowDef="displayedColumns"></tr>
            <tr mat-row *matRowDef="let row; columns: displayedColumns;"></tr>
            <tr class="mat-row" *matNoDataRow>
              <td class="mat-cell empty-row" [attr.colspan]="displayedColumns.length">
                No orders yet.
              </td>
            </tr>
          </table>
        </mat-card>
      }
    </div>
  `,
  styles: [`
    .submit-card { margin-bottom: 16px; }
    .hint { font-size: 13px; color: var(--rw-text-secondary); margin: 0 0 12px; max-width: 640px; }
    .submit-form { display: flex; align-items: flex-start; gap: 12px; flex-wrap: wrap; }
    .submit-form mat-form-field { flex: 1; min-width: 200px; }
    code { word-break: break-all; font-size: 12px; }
    .actions-cell { display: flex; gap: 8px; justify-content: flex-end; }
    .payment-instructions { display: flex; flex-direction: column; gap: 2px; font-size: 12px; text-align: right; }
    .order-note { font-size: 12px; color: var(--rw-text-secondary); max-width: 300px; text-align: right; }
    .order-note.warn { color: var(--rw-text-danger); }
    .rejection-reason { font-size: 12px; color: var(--rw-text-danger); max-width: 260px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .empty-row { text-align: center; padding: 32px; color: var(--rw-text-muted); }
    .table-card { overflow-x: auto; }
    .table-card table { min-width: 820px; }
    .load-error { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 10px; padding-block: 40px; color: var(--rw-text-secondary); }
    .load-error mat-icon { color: var(--rw-text-danger); }
  `],
})
export class OrdersComponent implements OnInit {
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly orderService = inject(SubscriptionOrderService);
  private readonly snackBar = inject(MatSnackBar);

  orders: SubscriptionOrder[] = [];
  offerings: Offering[] = [];
  offeringsLoading = true;
  offeringsError = false;
  loading = true;
  loadError = false;
  submitting = false;
  actingOn: string | null = null;

  form = { assetId: '', walletAddress: '', requestedAmount: null as number | null };

  readonly displayedColumns = [
    'assetId', 'requestedAmount', 'allocatedAmount', 'walletAddress', 'status', 'submittedAt', 'actions',
  ];

  get selected(): Offering | undefined {
    return this.offerings.find((o) => o.assetId === this.form.assetId);
  }

  get canSubmit(): boolean {
    return !!this.selected && !!this.form.walletAddress
      && this.form.requestedAmount !== null && this.form.requestedAmount > 0;
  }

  ngOnInit(): void {
    this.loadOfferings();
    this.load();
  }

  loadOfferings(): void {
    this.offeringsLoading = true;
    this.offeringsError = false;
    this.orderService.myOfferings().subscribe({
      next: (offerings) => {
        this.offerings = offerings;
        this.offeringsLoading = false;
        this.cdr.markForCheck();
      },
      error: () => {
        this.offeringsLoading = false;
        this.offeringsError = true;
        this.cdr.markForCheck();
      },
    });
  }

  /** Keeps the wallet only if the chosen offering allows it; a single candidate is preselected. */
  offeringChanged(): void {
    const wallets = this.selected?.wallets ?? [];
    if (!wallets.includes(this.form.walletAddress)) {
      this.form.walletAddress = wallets.length === 1 ? wallets[0] : '';
    }
  }

  load(): void {
    this.loading = true;
    this.loadError = false;
    this.orderService.myOrders().subscribe({
      next: (orders) => {
        this.orders = orders;
        this.loading = false;
        this.cdr.markForCheck();
      },
      error: () => {
        this.loading = false;
        this.loadError = true;
        this.cdr.markForCheck();
      },
    });
  }

  submitOrder(): void {
    if (this.submitting || !this.canSubmit) return;
    this.submitting = true;
    this.orderService.submit(this.form.assetId, this.form.walletAddress, this.form.requestedAmount!).subscribe({
      next: () => {
        this.submitting = false;
        this.form = { assetId: '', walletAddress: '', requestedAmount: null };
        this.snackBar.open('Order submitted.', 'Dismiss', { duration: 4000 });
        this.cdr.markForCheck();
        this.load();
      },
      error: (err) => {
        this.submitting = false;
        this.snackBar.open(err?.error?.message ?? 'Failed to submit order.', 'Dismiss', { duration: 5000 });
        this.cdr.markForCheck();
      },
    });
  }

  cancel(order: SubscriptionOrder): void {
    if (this.actingOn) return;
    this.actingOn = order.id;
    this.orderService.cancel(order.id).subscribe({
      next: () => {
        this.actingOn = null;
        this.snackBar.open('Order cancelled.', 'Dismiss', { duration: 4000 });
        this.cdr.markForCheck();
        this.load();
      },
      error: (err) => {
        this.actingOn = null;
        this.snackBar.open(err?.error?.message ?? 'Failed to cancel order.', 'Dismiss', { duration: 5000 });
        this.cdr.markForCheck();
      },
    });
  }

  /** The reference the investor puts on the bank transfer so the issuer can match it to the order. */
  paymentReference(order: SubscriptionOrder): string {
    return 'SUB-' + order.id.slice(0, 8).toUpperCase();
  }

  accept(order: SubscriptionOrder): void {
    if (this.actingOn) return;
    this.actingOn = order.id;
    this.orderService.accept(order.id).subscribe({
      next: () => {
        this.actingOn = null;
        this.snackBar.open('Allocation accepted — please pay by the stated deadline. The position is entered once payment is confirmed.', 'Dismiss', { duration: 7000 });
        this.cdr.markForCheck();
        this.load();
      },
      error: (err) => {
        this.actingOn = null;
        this.snackBar.open(err?.error?.message ?? 'Failed to accept the allocation.', 'Dismiss', { duration: 5000 });
        this.cdr.markForCheck();
      },
    });
  }
}
