import { CommonModule } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { firstValueFrom } from 'rxjs';
import { TradingService } from '../../core/api/trading.service';
import { formatTokenAmountGrouped } from '../../core/lending/token-amount.util';
import type { TradeDvp, TradeExecution } from '../../core/models';
import { deliver, payIn, returnPayment } from '../../core/trading/dvp.flow';
import { WalletService } from '../../core/wallet/wallet.service';

export interface TradeDvpDialogData {
  trade: TradeExecution;
}

/** Which of the two signatures (or the way back) this party may give now. */
export function dvpActions(trade: Pick<TradeExecution, 'settlementStatus'>, dvp: TradeDvp) {
  const locked = dvp.chainState === 'LOCKED';
  const open = !dvp.expired && !dvp.refusal && !dvp.problem;
  return {
    payIn: dvp.side === 'BUY' && dvp.chainState === 'NONE' && trade.settlementStatus === 'PENDING' && open,
    deliver: dvp.side === 'SELL' && locked && trade.settlementStatus === 'PAYMENT_LOCKED' && open,
    // The contract lets the seller return the money at any time, and the buyer once the deadline passed.
    returnPayment: locked && (dvp.side === 'SELL' || dvp.expired),
  };
}

@Component({
  selector: 'app-trade-dvp-dialog',
  standalone: true,
  imports: [CommonModule, MatDialogModule, MatButtonModule, MatProgressSpinnerModule],
  template: `
    <h2 mat-dialog-title>Settle on chain: {{ data.trade.assetName }}</h2>
    <mat-dialog-content>
      @if (dvp(); as dvp) {
        <p class="intro">
          @if (dvp.side === 'BUY') {
            You pay into the settlement contract first. When the seller delivers, the units reach your wallet and the
            seller is paid in the same transaction. After the deadline you can take the payment back.
          } @else {
            The buyer pays into the settlement contract first. When you deliver, you are paid in the same transaction.
          }
        </p>
        <dl>
          <dt>{{ dvp.side === 'BUY' ? 'You pay' : 'You receive' }}</dt>
          <dd>{{ paymentText() }}</dd>
          <dt>{{ dvp.side === 'BUY' ? 'You receive' : 'You deliver' }}</dt>
          <dd>{{ dvp.assetAmount }} units</dd>
          <dt>Network</dt>
          <dd>{{ dvp.chainName ?? 'Chain' }} (id {{ dvp.chainId }})</dd>
          <dt>Your wallet</dt>
          <dd class="mono">{{ dvp.side === 'BUY' ? dvp.buyerWallet : dvp.sellerWallet }}</dd>
          <dt>Deadline</dt>
          <dd>{{ dvp.expiresAt | date:'medium' }}</dd>
        </dl>
        <p class="state" role="status">{{ stateText() }}</p>
        @if (dvp.problem) { <p class="alert" role="alert">{{ dvp.problem }}</p> }
        @if (dvp.refusal) { <p class="alert" role="alert">{{ dvp.refusal }}</p> }
      } @else if (!error()) {
        <mat-spinner diameter="32" aria-label="Reading the trade"></mat-spinner>
      }
      @if (notice()) { <p class="state" role="status">{{ notice() }}</p> }
      @if (error()) { <p class="alert" role="alert">{{ error() }}</p> }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" mat-dialog-close>Close</button>
      <button mat-button type="button" [disabled]="busy()" (click)="load()">Refresh</button>
      @if (actions(); as actions) {
        @if (actions.returnPayment) {
          <button mat-stroked-button type="button" [disabled]="busy()" (click)="run('return')">
            {{ dvp()?.side === 'BUY' ? 'Take the payment back' : 'Return the payment' }}
          </button>
        }
        @if (actions.payIn) {
          <button mat-flat-button color="primary" type="button" [disabled]="busy()" (click)="run('pay')">Pay in</button>
        }
        @if (actions.deliver) {
          <button mat-flat-button color="primary" type="button" [disabled]="busy()" (click)="run('deliver')">Deliver and get paid</button>
        }
      }
    </mat-dialog-actions>
  `,
  styles: [`
    .intro, .state { font-size: 13px; color: var(--rw-text-secondary); }
    dl { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 6px 16px; margin: 12px 0; font-size: 13px; }
    dt { color: var(--rw-text-muted); }
    dd { margin: 0; color: var(--rw-text-primary); overflow-wrap: anywhere; }
    .mono { font-family: 'IBM Plex Mono', monospace; font-size: 12px; }
    .alert { color: var(--rw-text-danger); font-size: 13px; }
    mat-dialog-actions { row-gap: 8px; }
  `],
})
export class TradeDvpDialogComponent implements OnInit {
  readonly data = inject<TradeDvpDialogData>(MAT_DIALOG_DATA);
  private readonly trading = inject(TradingService);
  private readonly wallet = inject(WalletService);

  readonly dvp = signal<TradeDvp | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  /** Set once this dialog sent a transaction: the register has not seen it yet, so nothing is offered twice. */
  private readonly sent = signal(false);

  readonly actions = computed(() => {
    const dvp = this.dvp();
    return dvp && !this.sent() ? dvpActions(this.data.trade, dvp) : null;
  });

  readonly paymentText = computed(() => {
    const dvp = this.dvp();
    if (!dvp) return '';
    // Shown as money: at least the currency's minor units ("537.10", not "537.1").
    const [whole, fraction = ''] = formatTokenAmountGrouped(BigInt(dvp.paymentAmount), dvp.paymentDecimals).split('.');
    const cents = fraction.padEnd(dvp.currency ? new Intl.NumberFormat('en', { style: 'currency', currency: dvp.currency })
      .resolvedOptions().maximumFractionDigits ?? 2 : 2, '0');
    return `${whole}${cents ? '.' + cents : ''} ${dvp.currency ?? ''}`.trim();
  });

  readonly stateText = computed(() => {
    const dvp = this.dvp();
    switch (dvp?.chainState) {
      case 'NONE': return dvp.expired ? 'The deadline passed and nothing was paid in.' : 'Nothing is paid in yet.';
      case 'LOCKED': return dvp.expired
        ? 'The payment is still in the contract and the deadline has passed.'
        : 'The payment is in the contract.';
      case 'SETTLED': return 'Settled on chain: units and payment changed hands.';
      case 'CANCELLED': return 'The payment was returned to the buyer.';
      default: return 'The chain cannot be read right now. Try again shortly.';
    }
  });

  ngOnInit(): void {
    void this.load();
  }

  async load(): Promise<void> {
    try {
      this.dvp.set(await firstValueFrom(this.trading.settlementDetails(this.data.trade.id)));
    } catch (err: unknown) {
      this.error.set(this.message(err));
    }
  }

  async run(step: 'pay' | 'deliver' | 'return'): Promise<void> {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    try {
      // Read again right before signing: the compliance checks and the chain may have moved on.
      const dvp = await firstValueFrom(this.trading.settlementDetails(this.data.trade.id));
      this.dvp.set(dvp);
      const allowed = dvpActions(this.data.trade, dvp);
      if (!(step === 'pay' ? allowed.payIn : step === 'deliver' ? allowed.deliver : allowed.returnPayment)) {
        return;
      }
      await (step === 'pay' ? payIn : step === 'deliver' ? deliver : returnPayment)(this.wallet, dvp);
      this.sent.set(true);
      this.notice.set('Sent and mined. The register follows once the transaction is final; this usually takes a minute or less.');
      await this.load();
    } catch (err: unknown) {
      this.error.set(this.message(err));
    } finally {
      this.busy.set(false);
    }
  }

  private message(err: unknown): string {
    const e = err as { error?: { message?: string }; message?: string };
    return e?.error?.message ?? e?.message ?? 'The step did not work.';
  }
}
