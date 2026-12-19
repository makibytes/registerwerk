import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { PageHeaderComponent } from '@registerwerk/ui';
import { forkJoin, of } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { KeyMigrationService } from '../../core/api/key-migration.service';
import { AuthService } from '../../core/auth/auth.service';
import { KeyMigration, KeyMigrationStatus, KeyMigrationWallet } from '../../core/models';
import { WalletService } from '../../core/wallet/wallet.service';

const EVM_ADDRESS = /^0x[0-9a-fA-F]{40}$/;

const STATUS_LABELS: Record<KeyMigrationStatus, string> = {
  REQUESTED: 'Waiting for your identity check',
  VERIFIED: 'Waiting for the registry’s approval',
  IN_PROGRESS: 'Being moved',
  COMPLETED: 'Completed',
  REJECTED: 'Rejected',
  CANCELLED: 'Cancelled',
};

/**
 * For a holder whose wallet key is lost, stolen or no longer safe: ask the registry to move the positions to a new
 * wallet. The old key is not needed, and nothing moves before the registry has checked the holder's identity.
 */
@Component({
  selector: 'app-key-migration',
  standalone: true,
  imports: [
    DatePipe, FormsModule, RouterLink, MatButtonModule, MatCardModule, MatFormFieldModule, MatIconModule,
    MatInputModule, MatProgressSpinnerModule, PageHeaderComponent,
  ],
  styles: [`
    .intro { color: var(--rw-text-secondary); font-size: 14px; line-height: 1.6; max-width: 760px; margin: 0 0 20px; }
    mat-card { margin-bottom: 20px; }
    h2 { font-size: 13px; font-weight: 600; text-transform: uppercase; letter-spacing: 0.5px; color: var(--rw-text-muted); margin: 0 0 12px; }
    h3 { margin: 0; font-size: 15px; font-weight: 700; }
    code { font-family: 'IBM Plex Mono', monospace; font-size: 12px; overflow-wrap: anywhere; }
    .row { display: flex; gap: 12px; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; padding: 12px 0; border-top: 1px solid var(--rw-border); }
    .row > div { min-width: 0; flex: 1 1 280px; }
    .sub { display: block; font-size: 12px; color: var(--rw-text-muted); margin-top: 4px; overflow-wrap: anywhere; }
    ul { margin: 6px 0 0; padding-left: 18px; font-size: 13px; line-height: 1.6; }
    mat-form-field { width: 100%; margin-bottom: 16px; }
    form { padding: 4px 0 8px; }
    form .actions { margin-bottom: 16px; }
    pre { background: var(--rw-bg); border: 1px solid var(--rw-border); border-radius: 8px; padding: 12px; font-family: 'IBM Plex Mono', monospace; font-size: 12px; white-space: pre-wrap; overflow-wrap: anywhere; }
    .actions { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
    .error { color: var(--rw-text-danger); font-size: 13px; margin: 8px 0; }
    .done { color: var(--rw-approved-fg); font-size: 13px; margin: 8px 0; }
    .warnings { background: var(--rw-pending-bg); color: var(--rw-pending-fg); border-radius: 8px; padding: 10px 14px 10px 30px; }
    .state { display: flex; align-items: center; gap: 12px; padding: 40px; color: var(--rw-text-muted); justify-content: center; }
  `],
  template: `
    <div class="page-container">
      <app-page-header title="Move to a new wallet" subtitle="When the key of a wallet is lost, stolen or no longer safe">
        <a mat-stroked-button routerLink="/positions"><mat-icon>arrow_back</mat-icon> My positions</a>
      </app-page-header>
      <p class="intro">
        Ask the registry to move your positions to a new wallet. You do not need the old key. The registry checks your
        identity, and two of its staff have to approve, before anything moves. Your entry in the register, with its
        rights and restrictions, stays the same; only the wallet address changes.
      </p>

      @if (loading()) {
        <div class="state"><mat-spinner diameter="32" /></div>
      } @else if (loadError()) {
        <div class="state" role="alert">
          <span>Your wallets could not be loaded.</span>
          <button mat-stroked-button type="button" (click)="load()">Retry</button>
        </div>
      } @else {
        @if (done()) { <p class="done" role="status">{{ done() }}</p> }

        <mat-card appearance="outlined">
          <mat-card-content>
            <h2>Your wallets in the register</h2>
            @for (wallet of wallets(); track wallet.walletAddress) {
              <div class="row">
                <div>
                  <code>{{ wallet.walletAddress }}</code>
                  <ul>
                    @for (position of wallet.positions; track position.assetId) {
                      <li>{{ position.assetName ?? position.assetId }}: {{ position.nominalAmount }} units</li>
                    }
                  </ul>
                </div>
                @if (openFor(wallet.walletAddress)) {
                  <span class="sub">A request for this wallet is open.</span>
                } @else if (!readOnly && selected() !== wallet.walletAddress) {
                  <button mat-stroked-button type="button" (click)="start(wallet.walletAddress)">Move this wallet</button>
                }
              </div>
              @if (selected() === wallet.walletAddress) {
                <form (ngSubmit)="submit()" [attr.aria-label]="'Move ' + wallet.walletAddress">
                  <mat-form-field appearance="outline" subscriptSizing="dynamic">
                    <mat-label>New wallet address</mat-label>
                    <input matInput name="newWallet" maxlength="255" [(ngModel)]="newWallet" (ngModelChange)="addressChanged()">
                    <mat-hint>A wallet that is not in the register yet, of the same kind of chain.</mat-hint>
                  </mat-form-field>
                  <mat-form-field appearance="outline">
                    <mat-label>What happened to the old key</mat-label>
                    <textarea matInput name="reason" rows="2" maxlength="1000" [(ngModel)]="reason"></textarea>
                  </mat-form-field>
                  @if (needsSignature()) {
                    <p class="intro">Show that you control the new wallet by signing this text with it.</p>
                    @if (message()) {
                      <pre>{{ message() }}</pre>
                    }
                    <div class="actions">
                      @if (!message()) {
                        <button mat-stroked-button type="button" (click)="showMessage()">Show the text to sign</button>
                      }
                      @if (walletAvailable) {
                        <button mat-stroked-button type="button" [disabled]="signing()" (click)="sign()">
                          <mat-icon>draw</mat-icon> Sign with browser wallet
                        </button>
                      }
                    </div>
                    <mat-form-field appearance="outline">
                      <mat-label>Signature</mat-label>
                      <textarea matInput name="signature" rows="2" [(ngModel)]="signature"></textarea>
                    </mat-form-field>
                  }
                  @if (error()) { <p class="error" role="alert">{{ error() }}</p> }
                  <div class="actions">
                    <button mat-flat-button type="submit" [disabled]="!valid() || sending()">Send request</button>
                    <button mat-button type="button" (click)="stop()">Cancel</button>
                  </div>
                </form>
              }
            } @empty {
              <p class="intro">No wallet of yours is named in the register.</p>
            }
          </mat-card-content>
        </mat-card>

        @if (requests().length) {
          <mat-card appearance="outlined">
            <mat-card-content>
              <h2>Your requests</h2>
              @for (request of requests(); track request.id) {
                <div class="row">
                  <div>
                    <h3>{{ statusLabel(request) }}</h3>
                    <span class="sub">
                      From <code>{{ request.oldWalletAddress }}</code> to <code>{{ request.newWalletAddress }}</code>
                    </span>
                    <span class="sub">Requested {{ request.requestedAt | date: 'medium' }}. {{ request.reason }}</span>
                    @if (request.closedReason) { <span class="sub">{{ request.closedReason }}</span> }
                    <ul>
                      @for (item of request.items; track item.id) {
                        <li>
                          {{ item.assetName }}: {{ item.amount }} units{{ item.chain ? ' on ' + item.chain : '' }}
                          {{ item.status === 'DONE' ? '(moved)' : item.frozen ? '(old wallet frozen)' : '' }}
                        </li>
                      }
                    </ul>
                    @if (request.warnings.length) {
                      <ul class="warnings">
                        @for (warning of request.warnings; track warning) { <li>{{ warning }}</li> }
                      </ul>
                    }
                  </div>
                  @if (request.status === 'REQUESTED' && !readOnly) {
                    <button mat-stroked-button type="button" (click)="withdraw(request)">Withdraw</button>
                  }
                </div>
              }
              @if (withdrawError()) { <p class="error" role="alert">{{ withdrawError() }}</p> }
            </mat-card-content>
          </mat-card>
        }
      }
    </div>
  `,
})
export class KeyMigrationComponent implements OnInit {
  private readonly service = inject(KeyMigrationService);
  private readonly walletService = inject(WalletService);
  private readonly auth = inject(AuthService);

  readonly wallets = signal<KeyMigrationWallet[]>([]);
  readonly requests = signal<KeyMigration[]>([]);
  readonly loading = signal(true);
  readonly loadError = signal(false);
  readonly selected = signal<string | null>(null);
  readonly message = signal('');
  readonly error = signal('');
  readonly withdrawError = signal('');
  readonly done = signal('');
  readonly sending = signal(false);
  readonly signing = signal(false);

  readonly readOnly = this.auth.isImpersonationReadOnly();
  readonly walletAvailable = this.walletService.isAvailable;

  newWallet = '';
  reason = '';
  signature = '';

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.loadError.set(false);
    this.fetch();
  }

  private fetch(): void {
    forkJoin({
      wallets: this.service.wallets(),
      // The list of requests must not hide the wallets if it fails on its own.
      requests: this.service.mine().pipe(catchError(() => of(null))),
    }).subscribe({
      next: ({ wallets, requests }) => {
        this.wallets.set(wallets);
        this.requests.set(requests ?? []);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  statusLabel(request: KeyMigration): string {
    return STATUS_LABELS[request.status];
  }

  openFor(wallet: string): boolean {
    return this.requests().some(r => r.oldWalletAddress.toLowerCase() === wallet.toLowerCase()
      && (r.status === 'REQUESTED' || r.status === 'VERIFIED' || r.status === 'IN_PROGRESS'));
  }

  start(wallet: string): void {
    this.selected.set(wallet);
    this.newWallet = '';
    this.reason = '';
    this.done.set('');
    this.addressChanged();
  }

  stop(): void {
    this.selected.set(null);
    this.error.set('');
  }

  addressChanged(): void {
    this.message.set('');
    this.signature = '';
    this.error.set('');
  }

  /** The registry can check signatures of EVM wallets; for other chains the identity check alone counts. */
  needsSignature(): boolean {
    return EVM_ADDRESS.test(this.newWallet.trim());
  }

  valid(): boolean {
    return !!this.newWallet.trim() && !!this.reason.trim() && (!this.needsSignature() || !!this.signature.trim());
  }

  showMessage(): void {
    this.service.message(this.selected()!, this.newWallet.trim()).subscribe({
      next: ({ message }) => this.message.set(message),
      error: e => this.error.set(e.error?.message ?? 'The text could not be loaded.'),
    });
  }

  sign(): void {
    this.signing.set(true);
    this.error.set('');
    this.service.message(this.selected()!, this.newWallet.trim()).subscribe({
      next: ({ message }) => {
        this.message.set(message);
        void this.signWithWallet(message);
      },
      error: e => {
        this.signing.set(false);
        this.error.set(e.error?.message ?? 'The text could not be loaded.');
      },
    });
  }

  private async signWithWallet(message: string): Promise<void> {
    try {
      const address = this.walletService.address() ?? await this.walletService.connect();
      if (address.toLowerCase() !== this.newWallet.trim().toLowerCase()) {
        throw new Error(`Your browser wallet is on ${address}. Switch it to the new wallet and sign again.`);
      }
      this.signature = await this.walletService.signMessage(message);
    } catch (e) {
      this.error.set(e instanceof Error ? e.message : 'Signing failed.');
    } finally {
      this.signing.set(false);
    }
  }

  submit(): void {
    if (!this.valid() || this.sending()) return;
    this.sending.set(true);
    this.error.set('');
    this.service.request({
      oldWalletAddress: this.selected()!,
      newWalletAddress: this.newWallet.trim(),
      reason: this.reason.trim(),
      signature: this.needsSignature() ? this.signature.trim() : undefined,
    }).subscribe({
      next: () => {
        this.sending.set(false);
        this.selected.set(null);
        this.done.set('Your request has been sent. The registry will contact you to check your identity.');
        this.fetch();
      },
      error: e => {
        this.sending.set(false);
        this.error.set(e.error?.message ?? 'The request could not be sent.');
      },
    });
  }

  withdraw(request: KeyMigration): void {
    this.withdrawError.set('');
    this.service.cancel(request.id, 'Withdrawn by the holder').subscribe({
      next: () => {
        this.done.set('The request has been withdrawn.');
        this.fetch();
      },
      error: e => this.withdrawError.set(e.error?.message ?? 'The request could not be withdrawn.'),
    });
  }
}
