import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar, MatSnackBarModule } from '@angular/material/snack-bar';
import { PageHeaderComponent } from '@registerwerk/ui';
import { Observable, forkJoin } from 'rxjs';
import { KeyMigrationService } from '../../core/api/key-migration.service';
import { AuthService } from '../../core/auth/auth.service';
import {
  IdentityMethod, KeyMigration, KeyMigrationItem, KeyMigrationRequest, KeyMigrationStatus, RegisterDivergenceCase,
} from '../../core/models';
import { openStepUp } from '../../shared/components/step-up/open-step-up';
import { withDualControl } from '../../shared/components/step-up/with-dual-control';
import {
  IDENTITY_METHODS, IdentityCheckDialogComponent, KeyMigrationRequestDialogComponent, RecordTransferDialogComponent,
  TextDialogComponent,
} from './key-migration-dialogs';

const STATUS_LABELS: Record<KeyMigrationStatus, string> = {
  REQUESTED: 'Waiting for identity check',
  VERIFIED: 'Waiting for approval',
  IN_PROGRESS: 'Moving',
  COMPLETED: 'Completed',
  REJECTED: 'Rejected',
  CANCELLED: 'Cancelled by holder',
};

/**
 * Moves holders from a wallet whose key is lost, stolen or no longer trusted to a new one, and lists the on-chain
 * movements the registry did not make.
 */
/** A freeze request succeeds even where the chain refuses a position, so the answer comes from the positions. */
function freezeOutcome(m: KeyMigration): string {
  const unfrozen = m.items.some(i => !!i.deploymentId && !i.frozen && (i.status === 'PENDING' || i.status === 'PREPARING'));
  return unfrozen ? 'Not every position was frozen: see the notes' : 'Freeze sent';
}

/** The same for an execution: a position that was refused stays pending and says why in its note. */
function executeOutcome(m: KeyMigration): string {
  if (m.items.some(i => i.status === 'PENDING' && i.note)) return 'Not everything was sent: see the notes';
  if (m.items.some(i => i.status === 'PREPARING')) return 'The new wallet is being registered: send again once confirmed';
  if (m.items.every(i => i.status === 'PENDING')) return 'Approved: nothing has been sent by the registry';
  return 'Sent';
}

@Component({
  selector: 'app-key-migrations',
  standalone: true,
  imports: [
    DatePipe, MatButtonModule, MatDialogModule, MatIconModule, MatProgressSpinnerModule, MatSnackBarModule,
    PageHeaderComponent,
  ],
  styles: [`
    .content-card { background: var(--rw-surface); border: 1px solid var(--rw-border); border-radius: 10px; margin-bottom: 20px; }
    .card-header { padding: 16px 20px; border-bottom: 1px solid var(--rw-border); display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
    .card-header h2 { font-size: 13px; font-weight: 600; color: var(--rw-text-muted); text-transform: uppercase; letter-spacing: 0.5px; margin: 0; }
    .card-note { margin: 0; padding: 14px 20px; font-size: 13px; line-height: 1.6; color: var(--rw-text-secondary); }
    code { font-family: 'IBM Plex Mono', monospace; font-size: 12px; overflow-wrap: anywhere; }
    .scroll { overflow-x: auto; }
    table { width: 100%; border-collapse: collapse; }
    thead th { font-size: 11px; font-weight: 600; letter-spacing: 0.5px; text-transform: uppercase; color: var(--rw-text-muted); padding: 10px 20px; text-align: left; border-bottom: 1px solid var(--rw-border); white-space: nowrap; }
    td { padding: 10px 20px; font-size: 13px; color: var(--rw-text-primary); vertical-align: top; border-bottom: 1px solid var(--rw-border); }
    td.number { text-align: right; font-variant-numeric: tabular-nums; }
    th.number { text-align: right; }
    .sub { display: block; font-size: 11px; color: var(--rw-text-muted); margin-top: 2px; overflow-wrap: anywhere; max-width: 320px; }
    .pill { display: inline-block; padding: 2px 8px; border-radius: 4px; font-size: 11px; font-weight: 700; white-space: nowrap; }
    .pill.ok { background: var(--rw-approved-bg); color: var(--rw-approved-fg); }
    .pill.warn { background: var(--rw-pending-bg); color: var(--rw-pending-fg); }
    .pill.bad { background: var(--rw-rejected-bg); color: var(--rw-rejected-fg); }
    .pill.off { background: var(--rw-bg); color: var(--rw-text-muted); border: 1px solid var(--rw-border); }
    .migration { border-bottom: 1px solid var(--rw-border); }
    .migration:last-child { border-bottom: 0; }
    .migration-head { padding: 16px 20px 0; display: flex; align-items: baseline; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
    .migration-head h3 { margin: 0; font-size: 15px; font-weight: 700; color: var(--rw-text-primary); }
    .facts { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 4px 16px; padding: 10px 20px 12px; margin: 0; font-size: 13px; }
    .facts dt { color: var(--rw-text-muted); }
    .facts dd { margin: 0; color: var(--rw-text-primary); overflow-wrap: anywhere; }
    .warnings { margin: 0 20px 12px; padding: 10px 14px 10px 30px; border-radius: 8px; background: var(--rw-pending-bg); color: var(--rw-pending-fg); font-size: 13px; line-height: 1.6; }
    .actions { display: flex; gap: 8px; flex-wrap: wrap; padding: 12px 20px 16px; }
    .loading-overlay { display: flex; align-items: center; justify-content: center; gap: 12px; padding: 40px; color: var(--rw-text-muted); }
  `],
  template: `
    <app-page-header
      title="Key migration"
      subtitle="Move holders to a new wallet, and follow up on movements the registry did not make" />

    @if (loading()) {
      <div class="loading-overlay"><mat-spinner diameter="36" /></div>
    } @else if (loadError()) {
      <div class="loading-overlay" role="alert">
        <mat-icon>error_outline</mat-icon>
        <span>The key migrations could not be loaded.</span>
        <button mat-stroked-button type="button" (click)="load()">Retry</button>
      </div>
    } @else {
      <div class="content-card">
        <div class="card-header">
          <h2>Movements the registry did not make</h2>
          @if (openCases()) { <span class="pill bad">{{ openCases() }} open</span> }
        </div>
        @if (!cases().length) {
          <p class="card-note">None found. The registry watches wallets that are being replaced, and every deployment
            on a chain whose signature scheme is declared broken.</p>
        } @else {
          <div class="scroll">
            <table aria-label="Divergence cases">
              <thead>
                <tr><th>Asset</th><th>Movement</th><th class="number">Units</th><th>Seen</th><th>State</th><th></th></tr>
              </thead>
              <tbody>
                @for (row of cases(); track row.id) {
                  <tr>
                    <td>
                      {{ row.assetName ?? row.assetId }}
                      <span class="sub">{{ row.detectionReason === 'BROKEN_SCHEME'
                        ? 'Chain with a broken signature scheme' : 'Wallet being replaced' }}</span>
                    </td>
                    <td>
                      <code>{{ row.fromAddress }}</code><br>to <code>{{ row.toAddress ?? '(burnt)' }}</code>
                      <span class="sub">Transaction <code>{{ row.txHash }}</code></span>
                    </td>
                    <td class="number">{{ row.amount }}</td>
                    <td>{{ row.occurredAt | date: 'medium' }}</td>
                    <td>
                      <span class="pill" [class.bad]="row.status === 'OPEN'" [class.ok]="row.status === 'RESOLVED'">{{ row.status }}</span>
                      @if (row.pauseOutcome) { <span class="sub">{{ row.pauseOutcome }}</span> }
                      @if (row.resolution) { <span class="sub">{{ row.resolution }}</span> }
                    </td>
                    <td>
                      @if (row.status === 'OPEN' && canDecide) {
                        <button mat-stroked-button type="button" (click)="resolve(row)">Resolve</button>
                      }
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      </div>

      <div class="content-card">
        <div class="card-header">
          <h2>Migrations</h2>
          @if (isAdmin) {
            <button mat-flat-button type="button" (click)="newRequest()"><mat-icon>add</mat-icon> New request</button>
          }
        </div>
        @if (!migrations().length) {
          <p class="card-note">No key migration has been requested.</p>
        }
        @for (m of migrations(); track m.id) {
          <section class="migration" [attr.aria-label]="'Key migration of ' + (m.legalEntityName ?? m.legalEntityId)">
            <div class="migration-head">
              <h3>{{ m.legalEntityName ?? m.legalEntityId }}</h3>
              <span class="pill" [class.ok]="m.status === 'COMPLETED'" [class.warn]="isOpen(m)"
                    [class.off]="m.status === 'REJECTED' || m.status === 'CANCELLED'">{{ statusLabel(m) }}</span>
            </div>
            <dl class="facts">
              <dt>From</dt><dd><code>{{ m.oldWalletAddress }}</code></dd>
              <dt>To</dt>
              <dd>
                <code>{{ m.newWalletAddress }}</code>
                <span class="sub">{{ m.newWalletProof === 'SIGNATURE'
                  ? 'Control shown by a signature of this wallet' : 'No signature of this wallet: check it yourself' }}</span>
              </dd>
              <dt>Reason</dt><dd>{{ m.reason }}</dd>
              <dt>Requested</dt><dd>{{ m.requestedAt | date: 'medium' }}</dd>
              <dt>Identity</dt>
              <dd>
                @if (m.identityMethod) {
                  {{ methodLabel(m.identityMethod) }}, {{ m.identityVerifiedAt | date: 'medium' }}
                  <span class="sub">{{ m.identityEvidence }}</span>
                } @else { Not checked }
              </dd>
              @if (m.completedAt) { <dt>Completed</dt><dd>{{ m.completedAt | date: 'medium' }}</dd> }
              @if (m.closedReason) { <dt>Closed</dt><dd>{{ m.closedReason }}</dd> }
            </dl>
            @if (m.warnings.length) {
              <ul class="warnings">
                @for (warning of m.warnings; track warning) { <li>{{ warning }}</li> }
              </ul>
            }
            <div class="scroll">
              <table [attr.aria-label]="'Positions of ' + (m.legalEntityName ?? m.legalEntityId)">
                <thead>
                  <tr><th>Asset</th><th>Where</th><th class="number">Units</th><th>State</th><th></th></tr>
                </thead>
                <tbody>
                  @for (item of m.items; track item.id) {
                    <tr>
                      <td>{{ item.assetName ?? item.assetId }} @if (item.isin) { <span class="sub">{{ item.isin }}</span> }</td>
                      <td>
                        {{ item.chain ?? 'Register only' }}
                        <span class="sub">{{ modeLabel(item) }}{{ item.frozen ? '; old wallet frozen' : '' }}</span>
                      </td>
                      <td class="number">{{ item.amount }}</td>
                      <td>
                        <span class="pill" [class.ok]="item.status === 'DONE'"
                              [class.warn]="item.status !== 'DONE' && item.status !== 'PENDING'"
                              [class.off]="item.status === 'PENDING'">{{ item.status }}</span>
                        @if (item.note) { <span class="sub">{{ item.note }}</span> }
                        @if (item.txHash) { <span class="sub">Transaction <code>{{ item.txHash }}</code></span> }
                      </td>
                      <td>
                        @if (recordable(m, item)) {
                          <button mat-stroked-button type="button" (click)="recordTransfer(m, item)">Record transfer</button>
                        }
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
            @if (isOpen(m) && canDecide) {
              <div class="actions">
                @if (m.status === 'REQUESTED') {
                  <button mat-flat-button type="button" (click)="verifyIdentity(m)">Record identity check</button>
                }
                @if (isAdmin && (m.status === 'VERIFIED' || m.status === 'IN_PROGRESS')) {
                  <button mat-flat-button type="button" (click)="execute(m)">
                    {{ m.status === 'VERIFIED' ? 'Move positions' : 'Send what is due' }}
                  </button>
                }
                @if (isAdmin && freezable(m)) {
                  <button mat-stroked-button type="button" (click)="freeze(m)">Freeze old wallet</button>
                }
                @if (isAdmin && m.status === 'IN_PROGRESS') {
                  <button mat-stroked-button type="button" (click)="refresh(m)">Check the chain</button>
                }
                @if (rejectable(m)) {
                  <button mat-stroked-button type="button" (click)="reject(m)">Reject</button>
                }
              </div>
            }
          </section>
        }
      </div>
    }
  `,
})
export class KeyMigrationsComponent implements OnInit {
  private readonly service = inject(KeyMigrationService);
  private readonly auth = inject(AuthService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  readonly migrations = signal<KeyMigration[]>([]);
  readonly cases = signal<RegisterDivergenceCase[]>([]);
  readonly loading = signal(true);
  readonly loadError = signal(false);
  readonly openCases = computed(() => this.cases().filter(c => c.status === 'OPEN').length);

  readonly isAdmin = this.auth.hasRole('REGISTRY_ADMIN');
  readonly canDecide = this.isAdmin || this.auth.hasRole('COMPLIANCE_OFFICER');

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.loadError.set(false);
    this.fetch();
  }

  /** Reads both lists again; the page stays on screen while it does. */
  private fetch(): void {
    forkJoin({ migrations: this.service.list(), cases: this.service.divergences() }).subscribe({
      next: ({ migrations, cases }) => {
        this.migrations.set(migrations);
        this.cases.set(cases);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  isOpen(m: KeyMigration): boolean {
    return m.status === 'REQUESTED' || m.status === 'VERIFIED' || m.status === 'IN_PROGRESS';
  }

  statusLabel(m: KeyMigration): string {
    return STATUS_LABELS[m.status];
  }

  methodLabel(method: IdentityMethod): string {
    return IDENTITY_METHODS.find(option => option.value === method)?.label ?? method;
  }

  modeLabel(item: KeyMigrationItem): string {
    if (item.mode === 'TRANSFER') return 'Forced transfer';
    return item.mode === 'MANUAL' ? 'Move it yourself, then record it' : 'Entry is re-pointed';
  }

  freezable(m: KeyMigration): boolean {
    return m.items.some(item => item.deploymentId && !item.frozen
      && (item.status === 'PENDING' || item.status === 'PREPARING'));
  }

  recordable(m: KeyMigration, item: KeyMigrationItem): boolean {
    return this.isAdmin && m.status === 'IN_PROGRESS' && !!item.deploymentId
      && item.status !== 'CONFIRMED' && item.status !== 'DONE';
  }

  /** Nothing may have left the old wallet: the server refuses otherwise. */
  rejectable(m: KeyMigration): boolean {
    return m.items.every(item => item.status === 'PENDING' || item.status === 'PREPARING');
  }

  newRequest(): void {
    this.dialog.open(KeyMigrationRequestDialogComponent, { width: '560px', maxWidth: '95vw' })
      .afterClosed().subscribe((request: KeyMigrationRequest | undefined) => {
        if (request) this.send(this.service.request(request), 'Request filed');
      });
  }

  verifyIdentity(m: KeyMigration): void {
    this.dialog.open(IdentityCheckDialogComponent, { width: '560px', maxWidth: '95vw' })
      .afterClosed().subscribe((check: { method: IdentityMethod; evidence: string } | undefined) => {
        if (!check) return;
        openStepUp(this.dialog, {
          requireDualControl: false,
          reason: 'Record the identity check for a key migration',
          action: 'HOLDER_KEY_MIGRATION_IDENTITY',
          target: `POST /api/v1/holder-key-migrations/${m.id}/identity`,
          targetBody: check,
        }).subscribe(result => {
          if (!result?.stepUpToken) return;
          this.send(this.service.verifyIdentity(m.id, check, result.stepUpToken), 'Identity check recorded');
        });
      });
  }

  freeze(m: KeyMigration): void {
    this.send(this.service.freeze(m.id), freezeOutcome);
  }

  execute(m: KeyMigration): void {
    withDualControl(this.dialog, {
      action: 'HOLDER_KEY_MIGRATION',
      reason: `Move the positions of ${m.legalEntityName ?? m.legalEntityId} to ${m.newWalletAddress}`,
      target: `POST /api/v1/holder-key-migrations/${m.id}/execute`,
      targetBody: undefined,
    }, tokens => this.send(this.service.execute(m.id, tokens), executeOutcome));
  }

  recordTransfer(m: KeyMigration, item: KeyMigrationItem): void {
    this.dialog.open(RecordTransferDialogComponent, {
      width: '560px', maxWidth: '95vw', data: { asset: item.assetName ?? item.assetId },
    }).afterClosed().subscribe((body: { txHash?: string; statement?: string } | undefined) => {
      if (!body) return;
      withDualControl(this.dialog, {
        action: 'HOLDER_KEY_MIGRATION',
        reason: `Record the transfer of ${item.assetName ?? item.assetId} to ${m.newWalletAddress}`,
        target: `POST /api/v1/holder-key-migrations/${m.id}/items/${item.id}/transfer`,
        targetBody: body,
      }, tokens => this.send(this.service.recordTransfer(m.id, item.id, body, tokens), 'Transfer recorded'));
    });
  }

  refresh(m: KeyMigration): void {
    this.send(this.service.refresh(m.id), 'Checked');
  }

  reject(m: KeyMigration): void {
    this.askText('Reject the request', 'The holder sees this reason.', 'Reason', reason => {
      openStepUp(this.dialog, {
        requireDualControl: false,
        reason: 'Reject a key migration',
        action: 'HOLDER_KEY_MIGRATION_REJECT',
        target: `POST /api/v1/holder-key-migrations/${m.id}/reject`,
        targetBody: { reason },
      }).subscribe(result => {
        if (!result?.stepUpToken) return;
        this.send(this.service.reject(m.id, reason, result.stepUpToken), 'Request rejected');
      });
    });
  }

  resolve(row: RegisterDivergenceCase): void {
    this.askText('Resolve the case',
      'Say what was found and done. A paused token stays paused until you unpause it.', 'Finding', resolution => {
        openStepUp(this.dialog, {
          requireDualControl: false,
          reason: 'Resolve a divergence case',
          action: 'REGISTER_DIVERGENCE_RESOLVE',
          target: `POST /api/v1/register-divergences/${row.id}/resolve`,
          targetBody: { resolution },
        }).subscribe(result => {
          if (!result?.stepUpToken) return;
          this.send(this.service.resolveDivergence(row.id, resolution, result.stepUpToken), 'Case resolved');
        });
      });
  }

  private askText(title: string, note: string, label: string, then: (text: string) => void): void {
    this.dialog.open(TextDialogComponent, { width: '520px', maxWidth: '95vw', data: { title, note, label } })
      .afterClosed().subscribe((text: string | undefined) => {
        if (text) then(text);
      });
  }

  private send<T>(call: Observable<T>, done: string | ((result: T) => string)): void {
    call.subscribe({
      next: result => {
        const message = typeof done === 'string' ? done : done(result);
        this.snackBar.open(message, 'OK', { duration: typeof done === 'string' ? 3000 : 6000 });
        this.fetch();
      },
      error: (e: { error?: { message?: string } }) => {
        this.snackBar.open(e.error?.message ?? 'That did not work', 'OK', { duration: 8000 });
        this.fetch();
      },
    });
  }
}
