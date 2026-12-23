import { Component, OnInit, inject, signal } from '@angular/core';
import { downloadBlob } from '@registerwerk/ui';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { forkJoin } from 'rxjs';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatMenuModule } from '@angular/material/menu';
import { MatTooltipModule } from '@angular/material/tooltip';
import { MatSnackBar, MatSnackBarModule } from '@angular/material/snack-bar';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatChipsModule } from '@angular/material/chips';
import { CantonPartyRequest, WalletService } from '../../core/api/wallet.service';
import { OperatorWallet, WalletDefault, WalletRole, WalletKey, walletRoleLabel } from '../../core/models';
import { AddressComponent } from '../../shared/components/address.component';
import { DualControlTokens } from '../../core/api/dual-control-headers';
import { StepUpDialogComponent, StepUpDialogResult } from '../../shared/components/step-up/step-up-dialog.component';
import { GenerateWalletDialogComponent } from './dialogs/generate-wallet-dialog.component';
import { ImportRawDialogComponent } from './dialogs/import-raw-dialog.component';
import { ImportKeystoreDialogComponent } from './dialogs/import-keystore-dialog.component';
import { ExportDialogComponent } from './dialogs/export-dialog.component';
import { SetDefaultDialogComponent } from './dialogs/set-default-dialog.component';
import { AttachHsmDialogComponent } from './dialogs/attach-hsm-dialog.component';
import { AttachKmsDialogComponent } from './dialogs/attach-kms-dialog.component';
import { AttachKeyDialogComponent } from './dialogs/attach-key-dialog.component';
import { AlgorithmBadgeComponent } from './algorithm-badge.component';

@Component({
  selector: 'app-wallets-list',
  standalone: true,
  imports: [
    CommonModule, RouterLink, MatIconModule, MatButtonModule, MatMenuModule, MatTooltipModule,
    MatSnackBarModule, MatDialogModule, MatChipsModule, AddressComponent, AlgorithmBadgeComponent,
  ],
  styles: [`
    .page-header { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 12px 24px; margin-bottom: 24px; }
    .page-header h1 { font-size: 21px; font-weight: 700; color: var(--rw-text-primary); letter-spacing: -0.4px; margin: 0; }
    .page-subtitle { font-size: 13px; color: var(--rw-text-secondary); margin: 4px 0 0; }
    .header-actions { display: flex; flex-wrap: wrap; gap: 8px; }
    .header-actions button { white-space: nowrap; }

    .content-card { background: var(--rw-surface); border: 1px solid var(--rw-border); border-radius: 10px; overflow-x: auto; }

    table { width: 100%; border-collapse: collapse; }
    thead th { font-size: 11px; font-weight: 600; letter-spacing: 0.5px; text-transform: uppercase; color: var(--rw-text-muted); padding: 12px 20px; text-align: left; border-bottom: 1px solid var(--rw-border); }
    tbody tr:not(:last-child) td { border-bottom: 1px solid var(--rw-border); }
    tbody tr:hover td { background: var(--rw-bg); }
    td { padding: 14px 20px; font-size: 13px; color: var(--rw-text-primary); vertical-align: middle; }
    .wallet-name-link { color: var(--rw-text-primary); text-decoration: none; font-weight: 600; }
    .wallet-name-link:hover { color: var(--rw-accent); text-decoration: underline; }

    .type-chip { display: inline-flex; align-items: center; padding: 2px 8px; border-radius: 4px; font-size: 10px; font-weight: 700; letter-spacing: 0.5px; text-transform: uppercase; }
    .type-chip.evm { background: rgba(98,126,234,.12); color: #627EEA; }
    .type-chip.solana { background: rgba(153,69,255,.12); color: #9945FF; }
    .type-chip.canton { background: rgba(255,107,53,.12); color: #FF6B35; }
    .type-chip.starknet, .type-chip.stellar { background: var(--rw-pending-bg); color: var(--rw-pending-fg); }
    .custody-chip { display:inline-flex;align-items:center;gap:4px;padding:3px 8px;border-radius:999px;font-size:10px;font-weight:700;background:var(--rw-approved-bg);color:var(--rw-approved-fg); }

    .default-chips { display: flex; flex-wrap: wrap; gap: 4px; }
    .default-chip { display: inline-flex; align-items: center; padding: 2px 7px; border-radius: 4px; font-size: 10px; font-weight: 600; background: rgba(34,197,94,.1); color: var(--rw-text-success); }

    .empty-state { padding: 60px 24px; text-align: center; }
    .empty-state mat-icon { font-size: 40px; width: 40px; height: 40px; color: var(--rw-text-muted); margin-bottom: 12px; }
    .empty-state p { color: var(--rw-text-muted); font-size: 14px; margin: 4px 0; }
    @media (max-width: 700px) {
      .page-header { gap: 12px; flex-direction: column; }
      .header-actions { flex-wrap: wrap; }
      table { min-width: 820px; }
    }
  `],
  template: `
    <div class="page-header">
      <div>
        <h1>Wallets</h1>
        <p class="page-subtitle">Operator signing wallets — one default wallet per chain and role (deployer, token owner, token agent, claim issuer …)</p>
      </div>
      <div class="header-actions">
        <button type="button" mat-stroked-button [matMenuTriggerFor]="importMenu">
          <mat-icon>upload</mat-icon> Import
        </button>
        <mat-menu #importMenu>
          <button type="button" mat-menu-item (click)="openImportRaw()"><mat-icon>key</mat-icon> Raw private key</button>
          <button type="button" mat-menu-item (click)="openImportKeystore()"><mat-icon>lock</mat-icon> Keystore file (JSON)</button>
        </mat-menu>
        <button type="button" mat-flat-button color="primary" (click)="openGenerate()">
          <mat-icon>add</mat-icon> Generate wallet
        </button>
        <button type="button" mat-stroked-button (click)="openAttachHsm()"><mat-icon>security</mat-icon> Attach HSM key</button>
        <button type="button" mat-stroked-button (click)="openAttachKms()"><mat-icon>cloud_lock</mat-icon> Attach KMS key</button>
        <button type="button" mat-stroked-button (click)="openAttachKey()" matTooltip="Ed25519 key of a PKCS#11 token or cloud KMS, as a Solana or Stellar wallet"><mat-icon>vpn_key</mat-icon> Attach Ed25519 key</button>
      </div>
    </div>

    <div class="content-card">
      @if (loading()) {
        <div class="empty-state" role="status">
          <mat-icon>hourglass_top</mat-icon>
          <p>Loading wallets…</p>
        </div>
      } @else if (loadError()) {
        <div class="empty-state" role="alert">
          <mat-icon>error_outline</mat-icon>
          <p><strong>Wallets could not be loaded</strong></p>
          <button mat-stroked-button type="button" (click)="load()">Retry</button>
        </div>
      } @else if (wallets().length === 0) {
        <div class="empty-state">
          <mat-icon>wallet</mat-icon>
          <p><strong>No wallets configured</strong></p>
          <p>Generate a new wallet or import an existing one to get started.</p>
        </div>
      } @else {
        <table>
          <thead>
            <tr>
              <th>Name</th>
              <th>Type</th>
              <th>Address</th>
              <th>Key</th>
              <th>Custody</th>
              <th>Default for chains</th>
              <th>Created</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            @for (wallet of wallets(); track wallet.id) {
              <tr>
                <td><a class="wallet-name-link" [routerLink]="['/wallets', wallet.id]">{{ wallet.name }}</a></td>
                <td><span class="type-chip" [class.evm]="wallet.type === 'EVM'" [class.solana]="wallet.type === 'SOLANA'" [class.canton]="wallet.type === 'CANTON'" [class.starknet]="wallet.type === 'STARKNET'" [class.stellar]="wallet.type === 'STELLAR'">{{ wallet.type }}</span></td>
                <td><app-address [address]="wallet.address" /></td>
                <td>
                  @if (primaryKey(wallet); as key) {
                    <app-algorithm-badge [keyType]="key.keyType" [state]="key.algorithmState" [quantumResistant]="key.quantumResistant" />
                  } @else {
                    <span style="color: var(--rw-text-muted); font-size: 12px">Participant</span>
                  }
                </td>
                <td><span class="custody-chip"><mat-icon style="font-size:14px;width:14px;height:14px">{{ wallet.custodyType === 'PKCS11' ? 'security' : wallet.custodyType === 'KMS' ? 'cloud_lock' : wallet.custodyType === 'PARTICIPANT' ? 'hub' : 'encrypted' }}</mat-icon>{{ wallet.custodyType }}</span></td>
                <td>
                  <div class="default-chips">
                    @for (chainId of wallet.defaultForChains; track chainId) {
                      <span class="default-chip" [matTooltip]="rolesOnChain(wallet, chainId)">{{ chainLabel(chainId) }} · {{ roleCount(wallet, chainId) }} roles</span>
                    }
                    @if (wallet.defaultForChains.length === 0) {
                      <span style="color: var(--rw-text-muted); font-size: 12px">None</span>
                    }
                  </div>
                </td>
                <td style="font-size: 12px; color: var(--rw-text-muted)">{{ wallet.createdAt | date:'mediumDate' }}</td>
                <td>
                  <button type="button" mat-icon-button [matMenuTriggerFor]="actionMenu" aria-label="More actions">
                    <mat-icon>more_vert</mat-icon>
                  </button>
                  <mat-menu #actionMenu>
                    <button type="button" mat-menu-item [routerLink]="['/wallets', wallet.id]"><mat-icon>open_in_new</mat-icon> View details</button>
                    <button type="button" mat-menu-item (click)="openSetDefault(wallet)"><mat-icon>star</mat-icon> Set as default</button>
                    <button type="button" mat-menu-item (click)="exportKeystore(wallet)" [disabled]="wallet.type !== 'EVM' || wallet.custodyType !== 'SOFTWARE'"><mat-icon>download</mat-icon> Export keystore</button>
                    <button type="button" mat-menu-item (click)="rename(wallet)"><mat-icon>edit</mat-icon> Rename</button>
                    <button type="button" mat-menu-item (click)="delete(wallet)" style="color: var(--rw-text-danger)"><mat-icon>delete_outline</mat-icon> Delete</button>
                  </mat-menu>
                </td>
              </tr>
            }
          </tbody>
        </table>
      }
    </div>
  `,
})
export class WalletsListComponent implements OnInit {
  private readonly walletService = inject(WalletService);
  private readonly snackBar      = inject(MatSnackBar);
  private readonly dialog        = inject(MatDialog);

  readonly wallets  = signal<OperatorWallet[]>([]);
  readonly defaults = signal<WalletDefault[]>([]);
  readonly loading = signal(true);
  readonly loadError = signal(false);

  ngOnInit(): void { this.load(); }

  load(): void {
    this.loading.set(true);
    this.loadError.set(false);
    forkJoin({
      wallets: this.walletService.listWallets(),
      defaults: this.walletService.listDefaults(),
    }).subscribe({
      next: ({ wallets, defaults }) => {
        this.wallets.set(wallets);
        this.defaults.set(defaults);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  /** The key that signs for the wallet, with the algorithm the crypto policy currently rates. */
  primaryKey(wallet: OperatorWallet): WalletKey | undefined {
    return wallet.keys.find(k => k.role === 'PRIMARY' && k.state === 'ACTIVE');
  }

  roleCount(wallet: OperatorWallet, chainId: string): number {
    return wallet.roles.filter(r => r.chainConfigId === chainId).length;
  }

  rolesOnChain(wallet: OperatorWallet, chainId: string): string {
    return wallet.roles.filter(r => r.chainConfigId === chainId).map(r => walletRoleLabel(r.role)).join(', ');
  }

  chainLabel(chainId: string): string {
    const d = this.defaults().find(x => x.chainConfigId === chainId);
    return d ? d.chainIdentifier.replace('_', ' ').toLowerCase() : chainId.slice(0, 8) + '…';
  }

  openGenerate() {
    this.dialog.open(GenerateWalletDialogComponent, { width: '440px' }).afterClosed().subscribe(r => {
      if (!r) return;
      if (r.type === 'CANTON') {
        this.registerCantonParty({ name: r.name, chainConfigId: r.chainConfigId });
        return;
      }
      this.withDualControl('WALLET_GENERATE', `Generate signing wallet "${r.name}"`, tokens => this.walletService.generate(r.name, r.type, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('Wallet generated', 'OK', { duration: 3000 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'Failed to generate wallet', 'OK', { duration: 4000 }),
      }), `POST /api/v1/admin/wallets/generate`, { name: r.name, type: r.type });
    });
  }

  private registerCantonParty(body: CantonPartyRequest) {
    this.withDualControl('WALLET_CANTON_PARTY', `Register Canton party wallet "${body.name}"`,
      tokens => this.walletService.registerCantonParty(body, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('Canton party registered', 'OK', { duration: 3000 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'Failed to register the Canton party', 'OK', { duration: 5000 }),
      }), `POST /api/v1/admin/wallets/canton-party`, body);
  }

  openImportRaw() {
    this.dialog.open(ImportRawDialogComponent, { width: '440px' }).afterClosed().subscribe(r => {
      if (!r) return;
      if (r.type === 'CANTON') {
        this.registerCantonParty({ name: r.name, partyId: r.partyId, chainConfigId: r.chainConfigId });
        return;
      }
      this.withDualControl('WALLET_IMPORT_RAW', `Import signing key "${r.name}"`, tokens => this.walletService.importRaw(r.name, r.type, r.privateKey, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('Wallet imported', 'OK', { duration: 3000 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'Import failed', 'OK', { duration: 4000 }),
      }), `POST /api/v1/admin/wallets/import-raw`);   // no targetBody: the body is the private key itself (opt-out reason)
    });
  }

  openImportKeystore() {
    this.dialog.open(ImportKeystoreDialogComponent, { width: '440px' }).afterClosed().subscribe(r => {
      if (!r) return;
      this.withDualControl('WALLET_IMPORT_KEYSTORE', `Import keystore "${r.name}"`, tokens => this.walletService.importKeystore(r.name, r.password, r.file, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('Keystore imported', 'OK', { duration: 3000 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'Import failed — check your password', 'OK', { duration: 4000 }),
      }), `POST /api/v1/admin/wallets/import-keystore`);
    });
  }

  openAttachHsm() {
    this.dialog.open(AttachHsmDialogComponent, { width: '480px' }).afterClosed().subscribe(r => {
      if (!r) return;
      this.withDualControl('WALLET_ATTACH_HSM', `Attach HSM key "${r.name}"`, tokens => this.walletService.attachHsm(r.name, r.keyAlias, r.address, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('HSM key verified and attached', 'OK', { duration: 3500 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'HSM key verification failed', 'OK', { duration: 5000 }),
      }), `POST /api/v1/admin/wallets/attach-hsm`, { name: r.name, keyAlias: r.keyAlias, address: r.address });
    });
  }

  openAttachKms() {
    this.dialog.open(AttachKmsDialogComponent, { width: '520px', maxWidth: '95vw' }).afterClosed().subscribe(r => {
      if (!r) return;
      this.withDualControl('WALLET_ATTACH_KMS', `Attach KMS key "${r.name}"`, tokens => this.walletService.attachKms(r, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('KMS key verified and attached', 'OK', { duration: 3500 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'KMS key verification failed', 'OK', { duration: 5000 }),
      }), `POST /api/v1/admin/wallets/attach-kms`, r);
    });
  }

  openAttachKey() {
    this.dialog.open(AttachKeyDialogComponent, { width: '540px', maxWidth: '95vw' }).afterClosed().subscribe(r => {
      if (!r) return;
      this.withDualControl('WALLET_ATTACH_KEY', `Attach ${r.custodyType} Ed25519 key "${r.name}"`, tokens => this.walletService.attachKey(r, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('Key verified and attached', 'OK', { duration: 3500 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'Key verification failed', 'OK', { duration: 5000 }),
      }), `POST /api/v1/admin/wallets/attach-key`, r);
    });
  }

  exportKeystore(wallet: OperatorWallet) {
    this.dialog.open(ExportDialogComponent, { width: '400px', data: { wallet } }).afterClosed().subscribe(r => {
      if (!r) return;
      // No target body: it carries the password, so the backend leaves this body out of the approval.
      this.withDualControl('WALLET_KEYSTORE_EXPORT', `Export the keystore of "${wallet.name}"`, tokens => {
        this.walletService.exportKeystore(wallet.id, r.password, tokens).subscribe({
          next: blob => {
            downloadBlob(blob, `wallet-${wallet.name}.json`);
            this.snackBar.open('Keystore exported', 'OK', { duration: 2500 });
          },
          error: () => this.snackBar.open('Export failed', 'OK', { duration: 3000 }),
        });
      }, `POST /api/v1/admin/wallets/${wallet.id}/export-keystore`);
    });
  }

  openSetDefault(wallet: OperatorWallet) {
    this.dialog.open(SetDefaultDialogComponent, { width: '520px', maxWidth: '95vw', data: { wallet } }).afterClosed()
      .subscribe((result: { chainIds: string[]; role: WalletRole | null } | undefined) => {
        if (!result || result.chainIds.length === 0) return;
        // An approval is single-use and bound to one request, so every chain needs its own approval.
        this.setDefaultFor(wallet, [...result.chainIds], result.role);
      });
  }

  private setDefaultFor(wallet: OperatorWallet, chainIds: string[], role: WalletRole | null): void {
    const cid = chainIds.shift();
    if (!cid) { this.load(); this.snackBar.open('Defaults updated', 'OK', { duration: 2500 }); return; }
    const what = role ? `the ${walletRoleLabel(role).toLowerCase()} role` : 'every role';
    this.withDualControl('WALLET_DEFAULT_CHANGED', `Give "${wallet.name}" ${what} on a chain`, tokens => {
      this.walletService.setDefault(cid, wallet.id, tokens, role ?? undefined).subscribe({
        next: () => this.setDefaultFor(wallet, chainIds, role),
        error: e => this.snackBar.open(e.error?.message ?? 'Failed to update the default', 'OK', { duration: 3000 }),
      });
    }, `PUT /api/v1/admin/wallet-defaults/${cid}`, role ? { walletId: wallet.id, role } : { walletId: wallet.id });
  }

  rename(wallet: OperatorWallet) {
    const name = prompt('New name:', wallet.name);
    if (!name || name === wallet.name) return;
    this.walletService.rename(wallet.id, name).subscribe({
      next: () => { this.load(); this.snackBar.open('Renamed', 'OK', { duration: 2000 }); },
      error: e => this.snackBar.open(e.error?.message ?? 'Rename failed', 'OK', { duration: 3000 }),
    });
  }

  delete(wallet: OperatorWallet) {
    if (!confirm(`Delete wallet "${wallet.name}"?\n\nThis is a soft delete: the encrypted key is kept for the retention period (default 90 days). `
        + `Deletion is refused for a chain default or for a key that has signed on-chain transactions — hand the authority over first (signer-rotation runbook).`)) return;
    this.withDualControl('WALLET_DELETE', `Delete signing wallet "${wallet.name}"`, tokens =>
      this.walletService.delete(wallet.id, tokens).subscribe({
        next: () => { this.load(); this.snackBar.open('Wallet deleted (retained for recovery)', 'OK', { duration: 3000 }); },
        error: e => this.snackBar.open(e.error?.message ?? 'Delete failed', 'OK', { duration: 6000 }),
      }), `DELETE /api/v1/admin/wallets/${wallet.id}`);
  }

  /** Step-up + second approver (4-eyes) for the signer-lifecycle actions (P4C-5). */
  private withDualControl(action: string, reason: string, run: (tokens: DualControlTokens) => void,
                          target?: string, targetBody?: unknown): void {
    this.dialog.open(StepUpDialogComponent, {
      data: { requireDualControl: true, reason, action, target, targetBody },
      width: '500px',
      disableClose: true,
    }).afterClosed().subscribe((result: StepUpDialogResult | undefined) => {
      if (result?.stepUpToken && result.dualControlToken) {
        run({ stepUpToken: result.stepUpToken, dualControlToken: result.dualControlToken });
      }
    });
  }
}
