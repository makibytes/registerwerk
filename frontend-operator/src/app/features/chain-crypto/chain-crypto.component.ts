import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar, MatSnackBarModule } from '@angular/material/snack-bar';
import { PageHeaderComponent } from '@registerwerk/ui';
import { forkJoin } from 'rxjs';
import { ChainCryptoService } from '../../core/api/chain-crypto.service';
import { CryptoStatusService } from '../../core/api/crypto-status.service';
import { AuthService } from '../../core/auth/auth.service';
import {
  AlgorithmOverride, AlgorithmOverrideGrant, ChainCapability, ChainCapabilityUpdate, accountModelLabel,
} from '../../core/models';
import { openStepUp } from '../../shared/components/step-up/open-step-up';
import { withDualControl } from '../../shared/components/step-up/with-dual-control';
import { AlgorithmBadgeComponent } from '../wallets/algorithm-badge.component';
import { BreakGlassDialogComponent } from './break-glass-dialog.component';
import { CapabilityDialogComponent } from './capability-dialog.component';

export interface ChainGroup {
  id: string;
  name: string;
  rows: ChainCapability[];
}

/**
 * What each chain can sign with, what the crypto policy says about it, and the break-glass windows that let a broken
 * algorithm sign for a short time.
 */
@Component({
  selector: 'app-chain-crypto',
  standalone: true,
  imports: [
    DatePipe, MatButtonModule, MatDialogModule, MatIconModule, MatProgressSpinnerModule, MatSnackBarModule,
    PageHeaderComponent, AlgorithmBadgeComponent,
  ],
  styles: [`
    .content-card { background: var(--rw-surface); border: 1px solid var(--rw-border); border-radius: 10px; overflow-x: auto; margin-bottom: 20px; }
    .card-header { padding: 16px 20px; border-bottom: 1px solid var(--rw-border); display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
    .card-header h2 { font-size: 13px; font-weight: 600; color: var(--rw-text-muted); text-transform: uppercase; letter-spacing: 0.5px; margin: 0; }
    .card-note { margin: 0; padding: 14px 20px; font-size: 13px; line-height: 1.6; color: var(--rw-text-secondary); }
    .card-note strong { color: var(--rw-text-primary); }
    .card-note.broken strong { color: var(--rw-text-danger); }
    code { font-family: 'IBM Plex Mono', monospace; font-size: 12px; overflow-wrap: anywhere; }

    table { width: 100%; border-collapse: collapse; }
    thead th { font-size: 11px; font-weight: 600; letter-spacing: 0.5px; text-transform: uppercase; color: var(--rw-text-muted); padding: 12px 20px; text-align: left; border-bottom: 1px solid var(--rw-border); white-space: nowrap; }
    td { padding: 12px 20px; font-size: 13px; color: var(--rw-text-primary); vertical-align: top; border-bottom: 1px solid var(--rw-border); }
    .chain-row th { text-align: left; padding: 10px 20px; font-size: 13px; font-weight: 700; color: var(--rw-text-primary); background: var(--rw-bg); border-bottom: 1px solid var(--rw-border); }
    .sub { display: block; font-size: 11px; color: var(--rw-text-muted); margin-top: 2px; overflow-wrap: anywhere; max-width: 260px; }
    .pill { display: inline-block; padding: 2px 8px; border-radius: 4px; font-size: 11px; font-weight: 700; white-space: nowrap; }
    .pill.ok { background: var(--rw-approved-bg); color: var(--rw-approved-fg); }
    .pill.warn { background: var(--rw-pending-bg); color: var(--rw-pending-fg); }
    .pill.bad { background: var(--rw-rejected-bg); color: var(--rw-rejected-fg); }
    .pill.off { background: var(--rw-bg); color: var(--rw-text-muted); border: 1px solid var(--rw-border); }
    .actions { text-align: right; }
    .loading-overlay { display: flex; align-items: center; justify-content: center; gap: 12px; padding: 40px; color: var(--rw-text-muted); }
  `],
  template: `
    <app-page-header
      title="Chain crypto"
      subtitle="Signature schemes per chain, and the emergency switch for a broken algorithm" />

    @if (loading()) {
      <div class="loading-overlay"><mat-spinner diameter="36" /></div>
    } @else if (loadError()) {
      <div class="loading-overlay" role="alert">
        <mat-icon>error_outline</mat-icon>
        <span>The chain capabilities could not be loaded.</span>
        <button mat-stroked-button type="button" (click)="load()">Retry</button>
      </div>
    } @else {
      <div class="content-card">
        <div class="card-header">
          <h2>Emergency switch</h2>
          @if (canBreakGlass && openable().length) {
            <button mat-flat-button type="button" (click)="openBreakGlass()">
              <mat-icon>lock_open</mat-icon> Open break-glass window
            </button>
          }
        </div>
        @if (status()?.level === 'BROKEN') {
          <p class="card-note broken">
            <strong>Declared broken: {{ status()!.brokenAlgorithms.join(', ') }}.</strong>
            The registry refuses to sign on chain with these algorithms unless a break-glass window is open. Follow the
            algorithm-break playbook in the operator documentation.
          </p>
        } @else {
          <p class="card-note">
            <strong>No algorithm is declared broken.</strong>
            To declare one, set <code>registerwerk.crypto.algorithm-states.&lt;id&gt;=BROKEN</code> and restart the
            backend. On-chain signing with it stops at once; this page then offers time-limited break-glass windows.
          </p>
        }
        @if (status()?.deprecatedAlgorithms?.length) {
          <p class="card-note">Deprecated, still in use: {{ status()!.deprecatedAlgorithms.join(', ') }}.</p>
        }
        @if (overrides().length) {
          <table aria-label="Break-glass windows">
            <thead>
              <tr><th>Algorithm</th><th>Reason</th><th>Opened</th><th>Until</th><th>State</th><th></th></tr>
            </thead>
            <tbody>
              @for (window of overrides(); track window.id) {
                <tr>
                  <td><code>{{ window.algorithm }}</code></td>
                  <td>{{ window.reason }}</td>
                  <td>{{ window.grantedAt | date: 'medium' }}</td>
                  <td>{{ window.expiresAt | date: 'medium' }}</td>
                  <td>
                    <span class="pill" [class.bad]="window.open" [class.off]="!window.open">{{ windowState(window) }}</span>
                  </td>
                  <td class="actions">
                    @if (window.open && canBreakGlass) {
                      <button mat-stroked-button type="button" (click)="closeBreakGlass(window)">Close window</button>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        }
      </div>

      <div class="content-card">
        <div class="card-header"><h2>Chain capabilities</h2></div>
        <p class="card-note">
          A wallet can only be made a default of a chain that has an active capability for its account model and
          algorithm. Planned and possible pairs show where a chain is heading; no adapter signs them yet.
        </p>
        <table aria-label="Chain capabilities">
          <thead>
            <tr><th>Account model</th><th>Scheme</th><th>Status</th><th>Signing</th><th></th></tr>
          </thead>
          @for (chain of chains(); track chain.id) {
            <tbody>
              <tr class="chain-row"><th colspan="5" scope="colgroup">{{ chain.name }}</th></tr>
              @for (row of chain.rows; track row.id) {
                <tr>
                  <td>
                    {{ modelLabel(row) }}
                    @if (row.accountClassHash) { <span class="sub">Class <code>{{ row.accountClassHash }}</code></span> }
                    @if (row.note) { <span class="sub">{{ row.note }}</span> }
                  </td>
                  <td>
                    <app-algorithm-badge [keyType]="row.scheme" [state]="row.schemeState"
                                         [quantumResistant]="row.quantumResistant" />
                  </td>
                  <td>
                    <span class="pill" [class.ok]="row.status === 'ACTIVE'" [class.warn]="row.status === 'PLANNED'"
                          [class.off]="row.status === 'POSSIBLE' || row.status === 'DISABLED'">{{ row.status }}</span>
                  </td>
                  <td>
                    <span class="pill" [class.bad]="row.blocked" [class.warn]="row.overridden"
                          [class.ok]="signing(row) === 'Signs'" [class.off]="!row.blocked && !row.overridden && signing(row) !== 'Signs'">
                      {{ signing(row) }}
                    </span>
                  </td>
                  <td class="actions">
                    @if (canEdit) {
                      <button mat-stroked-button type="button" (click)="edit(row)"
                              [attr.aria-label]="'Edit ' + chain.name + ', ' + modelLabel(row) + ', ' + row.scheme">Edit</button>
                    }
                  </td>
                </tr>
              }
            </tbody>
          }
        </table>
      </div>
    }
  `,
})
export class ChainCryptoComponent implements OnInit {
  private readonly service = inject(ChainCryptoService);
  private readonly statusService = inject(CryptoStatusService);
  private readonly auth = inject(AuthService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  readonly status = toSignal(this.statusService.status$);
  readonly capabilities = signal<ChainCapability[]>([]);
  readonly overrides = signal<AlgorithmOverride[]>([]);
  readonly loading = signal(true);
  readonly loadError = signal(false);

  readonly canEdit = this.auth.hasRole('REGISTRY_ADMIN');
  readonly canBreakGlass = this.auth.hasRole('REGISTRY_ADMIN') || this.auth.hasRole('COMPLIANCE_OFFICER');

  /** The capabilities by chain, in the order the server sorted them. */
  readonly chains = computed<ChainGroup[]>(() => {
    const groups = new Map<string, ChainGroup>();
    for (const row of this.capabilities()) {
      const group = groups.get(row.chainConfigId)
        ?? { id: row.chainConfigId, name: row.chainDisplayName, rows: [] };
      group.rows.push(row);
      groups.set(row.chainConfigId, group);
    }
    return [...groups.values()];
  });

  /** Broken algorithms without an open window. */
  readonly openable = computed(() => {
    const open = new Set(this.overrides().filter(w => w.open).map(w => w.algorithm));
    return (this.status()?.brokenAlgorithms ?? []).filter(id => !open.has(id));
  });

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.loadError.set(false);
    this.fetch();
  }

  /** Reads both lists again; the table stays on screen while it does. */
  private fetch(): void {
    forkJoin({ capabilities: this.service.capabilities(), overrides: this.service.overrides() }).subscribe({
      next: ({ capabilities, overrides }) => {
        this.capabilities.set(capabilities);
        this.overrides.set(overrides);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  private reloaded(message: string): void {
    this.snackBar.open(message, 'OK', { duration: 3000 });
    this.statusService.refresh();
    this.fetch();
  }

  private failed(error: { error?: { message?: string } }, fallback: string): void {
    this.snackBar.open(error.error?.message ?? fallback, 'OK', { duration: 8000 });
  }

  modelLabel(row: ChainCapability): string {
    return accountModelLabel(row.accountModel);
  }

  signing(row: ChainCapability): string {
    if (row.blocked) return 'Refused';
    if (row.overridden) return 'Break-glass';
    if (!row.implemented) return 'No adapter';
    return row.status === 'ACTIVE' ? 'Signs' : 'Off';
  }

  windowState(window: AlgorithmOverride): string {
    if (window.open) return 'Open';
    return window.revokedAt ? 'Closed' : 'Expired';
  }

  edit(row: ChainCapability): void {
    this.dialog.open(CapabilityDialogComponent, { width: '520px', maxWidth: '95vw', data: { capability: row } })
      .afterClosed().subscribe((update: ChainCapabilityUpdate | undefined) => {
        if (!update) return;
        openStepUp(this.dialog, {
          requireDualControl: false,
          reason: `Change ${row.scheme} on ${row.chainDisplayName}`,
          action: 'CHAIN_CAPABILITY_UPDATE',
          target: `PUT /api/v1/admin/chain-capabilities/${row.id}`,
          targetBody: update,
        }).subscribe(result => {
          if (!result?.stepUpToken) return;
          this.service.updateCapability(row.id, update, result.stepUpToken).subscribe({
            next: () => this.reloaded('Capability saved'),
            error: e => this.failed(e, 'The capability could not be saved'),
          });
        });
      });
  }

  openBreakGlass(): void {
    this.dialog.open(BreakGlassDialogComponent, { width: '520px', maxWidth: '95vw', data: { algorithms: this.openable() } })
      .afterClosed().subscribe((grant: AlgorithmOverrideGrant | undefined) => {
        if (!grant) return;
        withDualControl(this.dialog, {
          action: 'CRYPTO_ALGORITHM_OVERRIDE',
          reason: `Let ${grant.algorithm} sign for ${grant.minutes} minutes`,
          target: 'POST /api/v1/admin/crypto/algorithm-overrides',
          targetBody: grant,
        }, tokens => this.service.openBreakGlass(grant, tokens).subscribe({
          next: () => this.reloaded('Break-glass window opened'),
          error: e => this.failed(e, 'The window could not be opened'),
        }));
      });
  }

  closeBreakGlass(window: AlgorithmOverride): void {
    openStepUp(this.dialog, {
      requireDualControl: false,
      reason: `Close the break-glass window for ${window.algorithm}`,
      action: 'CRYPTO_ALGORITHM_OVERRIDE_REVOKE',
      target: `DELETE /api/v1/admin/crypto/algorithm-overrides/${window.id}`,
    }).subscribe(result => {
      if (!result?.stepUpToken) return;
      this.service.closeBreakGlass(window.id, result.stepUpToken).subscribe({
        next: () => this.reloaded('Break-glass window closed'),
        error: e => this.failed(e, 'The window could not be closed'),
      });
    });
  }
}
