import { Component, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatTooltipModule } from '@angular/material/tooltip';
import { MatSnackBar, MatSnackBarModule } from '@angular/material/snack-bar';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { StepUpDialogComponent, StepUpDialogResult } from '../../shared/components/step-up/step-up-dialog.component';
import { TransactionService } from '../../core/api/transaction.service';
import { WalletService } from '../../core/api/wallet.service';
import { OperatorWallet, WalletBalance, WalletDefault, WalletKey, custodyLabel, walletRoleLabel } from '../../core/models';
import { AlgorithmBadgeComponent } from './algorithm-badge.component';
import { RegisterKeyDialogComponent } from './dialogs/register-key-dialog.component';

import { RwDecimalPipe } from '@registerwerk/ui';

interface StarknetAccountRow {
  chainId: string;
  label: string;
  /** null while the chain is being read. */
  deployed: boolean | null;
  error: string | null;
}

@Component({
  selector: 'app-wallet-detail',
  standalone: true,
  imports: [
    CommonModule, RouterLink, MatIconModule, MatButtonModule, MatDialogModule,
    MatProgressSpinnerModule, MatTooltipModule, MatSnackBarModule, RwDecimalPipe, AlgorithmBadgeComponent,
  ],
  styles: [`
    .page-header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
    .page-header h1 { font-size: 21px; font-weight: 700; color: var(--rw-text-primary); letter-spacing: -0.4px; margin: 0; }
    .back-btn { color: var(--rw-text-secondary); }

    .content-card { background: var(--rw-surface); border: 1px solid var(--rw-border); border-radius: 10px; overflow-x: auto; margin-bottom: 20px; }
    .card-header { padding: 16px 20px; border-bottom: 1px solid var(--rw-border); display: flex; align-items: center; gap: 8px; }
    .card-header h2 { font-size: 13px; font-weight: 600; color: var(--rw-text-muted); text-transform: uppercase; letter-spacing: 0.5px; margin: 0; }
    .card-body { padding: 20px; }
    .account-note { margin: 0; padding: 14px 20px; font-size: 13px; color: var(--rw-text-secondary); }
    .type-chip.starknet, .chain-badge.starknet, .type-chip.stellar, .chain-badge.stellar { background: var(--rw-pending-bg); color: var(--rw-pending-fg); }
    .meta-item .type-chip { align-self: flex-start; }

    .wallet-meta { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; }
    .meta-item { display: flex; flex-direction: column; gap: 4px; }
    .meta-label { font-size: 11px; font-weight: 600; letter-spacing: 0.5px; text-transform: uppercase; color: var(--rw-text-muted); }
    .meta-value { font-size: 14px; color: var(--rw-text-primary); font-weight: 500; }

    .address-box { background: var(--rw-bg); border: 1px solid var(--rw-border); border-radius: 8px; padding: 12px 16px; display: flex; align-items: center; gap: 12px; margin-top: 16px; }
    .address-text { font-family: 'IBM Plex Mono', monospace; font-size: 13px; color: var(--rw-text-primary); word-break: break-all; flex: 1; }
    .copy-btn { flex-shrink: 0; color: var(--rw-text-secondary); }

    .type-chip { display: inline-flex; align-items: center; padding: 2px 8px; border-radius: 4px; font-size: 10px; font-weight: 700; letter-spacing: 0.5px; text-transform: uppercase; }
    .type-chip.evm { background: rgba(98,126,234,.12); color: #627EEA; }
    .type-chip.solana { background: rgba(153,69,255,.12); color: #9945FF; }
    .type-chip.canton { background: rgba(255,107,53,.12); color: #FF6B35; }

    table { width: 100%; border-collapse: collapse; }
    thead th { font-size: 11px; font-weight: 600; letter-spacing: 0.5px; text-transform: uppercase; color: var(--rw-text-muted); padding: 12px 20px; text-align: left; border-bottom: 1px solid var(--rw-border); }
    tbody tr:not(:last-child) td { border-bottom: 1px solid var(--rw-border); }
    td { padding: 14px 20px; font-size: 13px; color: var(--rw-text-primary); vertical-align: middle; }

    .balance-amount { font-size: 15px; font-weight: 600; font-family: 'IBM Plex Mono', monospace; }
    .balance-symbol { font-size: 11px; font-weight: 600; color: var(--rw-text-muted); margin-left: 4px; }
    .balance-error { color: var(--rw-text-danger); font-size: 12px; display: flex; align-items: center; gap: 4px; }
    .balance-loading { display: flex; align-items: center; gap: 8px; color: var(--rw-text-muted); font-size: 12px; }

    .chain-badge { display: inline-flex; align-items: center; gap: 6px; padding: 3px 8px; border-radius: 6px; font-size: 11px; font-weight: 600; }
    .chain-badge.evm { background: rgba(98,126,234,.08); color: #627EEA; }
    .chain-badge.solana { background: rgba(153,69,255,.08); color: #9945FF; }
    .chain-badge.canton { background: rgba(255,107,53,.08); color: #FF6B35; }

    .network-tag { font-size: 10px; font-weight: 600; padding: 1px 6px; border-radius: 3px; letter-spacing: 0.4px; text-transform: uppercase; margin-left: 6px; }
    .network-tag.mainnet { background: rgba(34,197,94,.1); color: var(--rw-text-success); }
    .network-tag.testnet { background: rgba(245,158,11,.1); color: var(--rw-text-warning); }

    .card-header .spacer { flex: 1; }
    .mono { font-family: 'IBM Plex Mono', monospace; font-size: 12px; word-break: break-all; }
    .state-chip { display: inline-flex; padding: 2px 8px; border-radius: 4px; font-size: 10px; font-weight: 700; letter-spacing: .5px; text-transform: uppercase; background: var(--rw-approved-bg); color: var(--rw-approved-fg); }
    .state-chip.retired { background: var(--rw-bg); color: var(--rw-text-muted); border: 1px solid var(--rw-border); }
    .state-chip.compromised { background: var(--rw-rejected-bg); color: var(--rw-rejected-fg); }
    .role-chips { display: flex; flex-wrap: wrap; gap: 6px; }
    .role-chip { display: inline-flex; padding: 2px 8px; border-radius: 4px; font-size: 11px; font-weight: 600; background: rgba(34,197,94,.1); color: var(--rw-text-success); }
    .key-actions { display: flex; gap: 4px; justify-content: flex-end; white-space: nowrap; }

    .loading-overlay { padding: 48px; text-align: center; color: var(--rw-text-muted); }
    .load-error { display: grid; justify-items: center; gap: 10px; color: var(--rw-text-danger); }
    @media (max-width: 620px) {
      .wallet-meta { grid-template-columns: 1fr; }
      .card-body { padding: 16px; }
      table { min-width: 560px; }
      table.keys-table { min-width: 780px; }
    }
  `],
  template: `
    <div class="page-header">
      <button type="button" mat-icon-button class="back-btn" routerLink="/wallets" aria-label="Back to wallets">
        <mat-icon>arrow_back</mat-icon>
      </button>
      @if (wallet()) {
        <div>
          <h1>{{ wallet()!.name }}</h1>
        </div>
      } @else {
        <h1>Wallet</h1>
      }
    </div>

    @if (loading()) {
      <div class="loading-overlay">
        <mat-spinner diameter="36" />
      </div>
    } @else if (loadError()) {
      <div class="loading-overlay load-error" role="alert">
        <mat-icon>error_outline</mat-icon>
        <span>Wallet details could not be loaded.</span>
        <button mat-stroked-button type="button" (click)="loadWallet()">Retry</button>
      </div>
    } @else if (wallet()) {
      <!-- Wallet info card -->
      <div class="content-card">
        <div class="card-header">
          <mat-icon style="font-size:16px;width:16px;height:16px;color:var(--rw-text-muted)">account_balance_wallet</mat-icon>
          <h2>Wallet Info</h2>
        </div>
        <div class="card-body">
          <div class="wallet-meta">
            <div class="meta-item">
              <span class="meta-label">Name</span>
              <span class="meta-value">{{ wallet()!.name }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">Type</span>
              <span class="type-chip" [class.evm]="wallet()!.type === 'EVM'" [class.solana]="wallet()!.type === 'SOLANA'" [class.canton]="wallet()!.type === 'CANTON'" [class.starknet]="wallet()!.type === 'STARKNET'" [class.stellar]="wallet()!.type === 'STELLAR'">
                {{ wallet()!.type }}
              </span>
            </div>
            <div class="meta-item">
              <span class="meta-label">Created</span>
              <span class="meta-value">{{ wallet()!.createdAt | date:'medium' }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">Default for</span>
              <span class="meta-value">{{ wallet()!.defaultForChains.length }} chain(s)</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">Custody</span>
              <span class="meta-value">{{ custodyLabel(wallet()!.custodyType) }}</span>
            </div>
            @if (wallet()!.keyReference) {
              <div class="meta-item"><span class="meta-label">Key reference</span><span class="meta-value">{{ wallet()!.keyReference }}</span></div>
            }
          </div>

          <div class="address-box">
            <span class="address-text">{{ wallet()!.address }}</span>
            <button type="button" mat-icon-button class="copy-btn" (click)="copyAddress()" matTooltip="Copy address" aria-label="Copy wallet address">
              <mat-icon>content_copy</mat-icon>
            </button>
          </div>
        </div>
      </div>

      <!-- Keys: the primary key signs; recovery and co-signer keys are recorded beside it -->
      <div class="content-card">
        <div class="card-header">
          <mat-icon style="font-size:16px;width:16px;height:16px;color:var(--rw-text-muted)">vpn_key</mat-icon>
          <h2>Keys</h2>
          <span class="spacer"></span>
          @if (wallet()!.type !== 'CANTON') {
            <button type="button" mat-stroked-button (click)="openRegisterKey()">
              <mat-icon>add</mat-icon> Record key
            </button>
          }
        </div>
        @if (wallet()!.keys.length === 0) {
          <p class="account-note">
            {{ wallet()!.type === 'CANTON' ? 'The participant holds the keys of a Canton party.' : 'No key is recorded for this wallet.' }}
          </p>
        } @else {
          <table class="keys-table" aria-label="Keys of this wallet">
            <thead><tr><th>Algorithm</th><th>Purpose</th><th>Custody</th><th>Reference</th><th>State</th><th></th></tr></thead>
            <tbody>
              @for (key of wallet()!.keys; track key.id) {
                <tr>
                  <td><app-algorithm-badge [keyType]="key.keyType" [state]="key.algorithmState" [quantumResistant]="key.quantumResistant" /></td>
                  <td>{{ keyPurpose(key) }}</td>
                  <td>{{ key.custodyType }}</td>
                  <td class="mono">{{ keyReference(key) }}</td>
                  <td><span class="state-chip" [class.retired]="key.state === 'RETIRED'" [class.compromised]="key.state === 'COMPROMISED'">{{ key.state }}</span></td>
                  <td>
                    @if (key.role !== 'PRIMARY' && key.state === 'ACTIVE') {
                      <div class="key-actions">
                        <button type="button" mat-button (click)="retireKey(key, false)">Retire</button>
                        <button type="button" mat-button style="color: var(--rw-text-danger)" (click)="retireKey(key, true)">Mark compromised</button>
                      </div>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
          <p class="account-note">The primary key signs for this wallet. Recorded recovery and co-signer keys do not sign yet: that needs the chain's account model to verify them.</p>
        }
      </div>

      <!-- Roles: which chains this wallet signs for, and in which capacity -->
      <div class="content-card">
        <div class="card-header">
          <mat-icon style="font-size:16px;width:16px;height:16px;color:var(--rw-text-muted)">badge</mat-icon>
          <h2>Roles</h2>
        </div>
        @if (rolesByChain().length === 0) {
          <p class="account-note">This wallet holds no role on any chain. Use <strong>Set as default</strong> on the <a routerLink="/wallets">wallets page</a> to give it one.</p>
        } @else {
          <table aria-label="Roles of this wallet per chain">
            <thead><tr><th>Chain</th><th>Roles</th></tr></thead>
            <tbody>
              @for (row of rolesByChain(); track row.chainId) {
                <tr>
                  <td>{{ row.label }}</td>
                  <td><div class="role-chips">@for (role of row.roles; track role) { <span class="role-chip">{{ role }}</span> }</div></td>
                </tr>
              }
            </tbody>
          </table>
        }
      </div>

      <!-- Starknet: a signer account exists on chain only once it has been deployed -->
      @if (wallet()!.type === 'STARKNET') {
        <div class="content-card">
          <div class="card-header">
            <mat-icon style="font-size:16px;width:16px;height:16px;color:var(--rw-text-muted)">verified_user</mat-icon>
            <h2>Signer Account</h2>
          </div>
          @if (wallet()!.defaultForChains.length === 0) {
            <p class="account-note">Set this wallet as the default of a Starknet chain to deploy its account.</p>
          } @else {
            <p class="account-note">
              The account pays for its own deployment: send STRK to the address above first. It can send
              transactions once it is deployed.
            </p>
            <table>
              <thead><tr><th>Chain</th><th>Account</th><th></th></tr></thead>
              <tbody>
                @for (account of starknetAccounts(); track account.chainId) {
                  <tr>
                    <td>{{ account.label }}</td>
                    <td>
                      @if (account.error) {
                        <span class="balance-error">{{ account.error }}</span>
                      } @else if (account.deployed === null) {
                        Checking…
                      } @else {
                        {{ account.deployed ? 'Deployed' : 'Not deployed' }}
                      }
                    </td>
                    <td>
                      @if (account.deployed === false) {
                        <button type="button" mat-stroked-button (click)="deployAccount(account.chainId, account.label)">
                          <mat-icon>rocket_launch</mat-icon> Deploy account
                        </button>
                      } @else if (account.error) {
                        <button type="button" mat-stroked-button (click)="loadStarknetAccounts()">Retry</button>
                      }
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          }
        </div>
      }

      <!-- Balances card (Canton has no native balance) -->
      @if (wallet()?.type === 'CANTON') {
        <div class="content-card">
          <div class="loading-overlay">
            <p style="color:var(--rw-text-muted)">
              Canton has no native currency. This party's units appear on the pages of the assets it holds.
            </p>
          </div>
        </div>
      } @else {
      <div class="content-card">
        <div class="card-header">
          <mat-icon style="font-size:16px;width:16px;height:16px;color:var(--rw-text-muted)">account_balance</mat-icon>
          <h2>Native Balances — Active Blockchains</h2>
        </div>

        @if (balancesLoading()) {
          <div class="loading-overlay">
            <div class="balance-loading">
              <mat-spinner diameter="20" />
              Fetching balances from connected nodes…
            </div>
          </div>
        } @else if (balancesError()) {
          <div class="loading-overlay load-error" role="alert">
            <mat-icon>cloud_off</mat-icon>
            <span>Balances could not be loaded.</span>
            <button mat-stroked-button type="button" (click)="loadBalances()">Retry</button>
          </div>
        } @else if (balances().length === 0) {
          <div class="loading-overlay">
            <p style="color:var(--rw-text-muted)">No active chains configured for this wallet type.</p>
          </div>
        } @else {
          <table>
            <thead>
              <tr>
                <th>Blockchain</th>
                <th>Network</th>
                <th>Balance</th>
              </tr>
            </thead>
            <tbody>
              @for (b of balances(); track b.chainConfigId) {
                <tr>
                  <td>
                    <span class="chain-badge" [class.evm]="wallet()!.type === 'EVM'" [class.solana]="wallet()!.type === 'SOLANA'" [class.canton]="wallet()!.type === 'CANTON'" [class.starknet]="wallet()!.type === 'STARKNET'" [class.stellar]="wallet()!.type === 'STELLAR'">
                      {{ b.chainDisplayName }}
                    </span>
                  </td>
                  <td>
                    <span class="network-tag" [class.mainnet]="isMainnet(b)" [class.testnet]="!isMainnet(b)">
                      {{ isMainnet(b) ? 'Mainnet' : 'Testnet' }}
                    </span>
                  </td>
                  <td>
                    @if (b.error) {
                      <span class="balance-error">
                        <mat-icon style="font-size:14px;width:14px;height:14px">error_outline</mat-icon>
                        {{ b.error }}
                      </span>
                    } @else {
                      <span class="balance-amount">{{ b.balance | rwDecimal:'1.4-8' }}</span>
                      <span class="balance-symbol">{{ b.nativeCurrencySymbol }}</span>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        }
      </div>
      }
    }
  `,
})
export class WalletDetailComponent implements OnInit {
  protected readonly custodyLabel = custodyLabel;
  private readonly route         = inject(ActivatedRoute);
  private readonly walletService = inject(WalletService);
  private readonly snackBar = inject(MatSnackBar);

  private readonly dialog = inject(MatDialog);
  private readonly txService = inject(TransactionService);

  private walletId = '';

  readonly starknetAccounts = signal<StarknetAccountRow[]>([]);
  private readonly chainNames = signal<Map<string, string>>(new Map());

  readonly wallet          = signal<OperatorWallet | null>(null);
  readonly balances        = signal<WalletBalance[]>([]);
  readonly loading         = signal(true);
  readonly balancesLoading = signal(true);
  readonly loadError = signal(false);
  readonly balancesError = signal(false);

  ngOnInit(): void {
    this.walletId = this.route.snapshot.paramMap.get('id') ?? '';
    this.loadWallet();
    this.loadBalances();
  }

  loadWallet(): void {
    if (!this.walletId) {
      this.loading.set(false);
      this.loadError.set(true);
      return;
    }
    this.loading.set(true);
    this.loadError.set(false);
    this.walletService.getById(this.walletId).subscribe({
      next: (wallet) => {
        this.wallet.set(wallet);
        this.loading.set(false);
        this.loadStarknetAccounts();
        this.walletService.listDefaults().subscribe({
          next: defaults => this.chainNames.set(new Map(defaults.map((d: WalletDefault) => [d.chainConfigId, d.chainDisplayName]))),
          error: () => { /* the chain names fall back to a short id */ },
        });
      },
      error: () => {
        this.wallet.set(null);
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  loadBalances(): void {
    if (!this.walletId) {
      this.balancesLoading.set(false);
      this.balancesError.set(true);
      return;
    }
    this.balancesLoading.set(true);
    this.balancesError.set(false);
    this.walletService.getBalances(this.walletId).subscribe({
      next: (balances) => {
        this.balances.set(balances);
        this.balancesLoading.set(false);
        // The balances carry the chains' display names.
        this.starknetAccounts.update(rows => rows.map(r => ({ ...r, label: this.chainLabel(r.chainId) })));
      },
      error: () => {
        this.balances.set([]);
        this.balancesLoading.set(false);
        this.balancesError.set(true);
      },
    });
  }

  loadStarknetAccounts(): void {
    const wallet = this.wallet();
    if (wallet?.type !== 'STARKNET') return;
    this.starknetAccounts.set(wallet.defaultForChains.map(
      chainId => ({ chainId, label: this.chainLabel(chainId), deployed: null, error: null })));
    for (const chainId of wallet.defaultForChains) {
      this.walletService.starknetAccount(chainId).subscribe({
        next: status => this.patchAccount(chainId, { deployed: status.deployed }),
        error: e => this.patchAccount(chainId, { error: e.error?.message ?? 'The account could not be read.' }),
      });
    }
  }

  /** Step-up and a second approver: the deployment spends the account's funds. */
  deployAccount(chainId: string, label: string): void {
    this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Deploy the Starknet signer account on ${label}`,
        action: 'STARKNET_ACCOUNT_DEPLOY',
        target: `POST /api/v1/admin/starknet/chains/${chainId}/account/deploy`,
      },
      width: '500px',
      disableClose: true,
    }).afterClosed().subscribe((result: StepUpDialogResult | undefined) => {
      if (!result?.stepUpToken || !result.dualControlToken) return;
      const tokens = { stepUpToken: result.stepUpToken, dualControlToken: result.dualControlToken };
      this.walletService.deployStarknetAccount(chainId, tokens).subscribe({
        next: ({ txId }) => {
          this.txService.track(txId, 'Starknet account deployment');
          this.snackBar.open('Account deployment submitted', 'OK', { duration: 4000 });
          this.loadStarknetAccounts();
        },
        error: e => this.snackBar.open(e.error?.message ?? 'Account deployment failed', 'OK', { duration: 8000 }),
      });
    });
  }

  private patchAccount(chainId: string, patch: Partial<StarknetAccountRow>): void {
    this.starknetAccounts.update(rows => rows.map(r => r.chainId === chainId ? { ...r, ...patch } : r));
  }

  private chainLabel(chainId: string): string {
    return this.balances().find(b => b.chainConfigId === chainId)?.chainDisplayName
      ?? this.chainNames().get(chainId) ?? chainId.slice(0, 8) + '…';
  }

  /** The roles of this wallet grouped by chain, in the order the chains first appear. */
  rolesByChain(): { chainId: string; label: string; roles: string[] }[] {
    const grouped = new Map<string, string[]>();
    for (const assignment of this.wallet()?.roles ?? []) {
      const roles = grouped.get(assignment.chainConfigId) ?? [];
      roles.push(walletRoleLabel(assignment.role));
      grouped.set(assignment.chainConfigId, roles);
    }
    return [...grouped].map(([chainId, roles]) => ({ chainId, label: this.chainLabel(chainId), roles }));
  }

  keyPurpose(key: WalletKey): string {
    return key.role === 'PRIMARY' ? 'Primary (signs)' : key.role === 'RECOVERY' ? 'Recovery' : 'Co-signer';
  }

  keyReference(key: WalletKey): string {
    if (key.keyRef) return key.keyRef;
    if (key.publicKey) return key.publicKey.length > 24 ? key.publicKey.slice(0, 12) + '…' + key.publicKey.slice(-8) : key.publicKey;
    return '—';
  }

  openRegisterKey(): void {
    const wallet = this.wallet();
    if (!wallet) return;
    this.dialog.open(RegisterKeyDialogComponent, { width: '540px', maxWidth: '95vw', data: { wallet } })
      .afterClosed().subscribe(body => {
        if (!body) return;
        this.withDualControl('WALLET_KEY_REGISTER', `Record a ${body.keyType} key for wallet "${wallet.name}"`,
          `POST /api/v1/admin/wallets/${wallet.id}/keys`, body, tokens =>
            this.walletService.registerKey(wallet.id, body, tokens).subscribe({
              next: () => { this.loadWallet(); this.snackBar.open('Key recorded', 'OK', { duration: 3000 }); },
              error: e => this.snackBar.open(e.error?.message ?? 'The key could not be recorded', 'OK', { duration: 6000 }),
            }));
      });
  }

  retireKey(key: WalletKey, compromised: boolean): void {
    const wallet = this.wallet();
    if (!wallet) return;
    this.withDualControl('WALLET_KEY_RETIRE',
      `${compromised ? 'Mark compromised' : 'Retire'} the ${key.keyType} key of wallet "${wallet.name}"`,
      `POST /api/v1/admin/wallets/${wallet.id}/keys/${key.id}/retire`, { compromised }, tokens =>
        this.walletService.retireKey(wallet.id, key.id, compromised, tokens).subscribe({
          next: () => { this.loadWallet(); this.snackBar.open(compromised ? 'Key marked compromised' : 'Key retired', 'OK', { duration: 3000 }); },
          error: e => this.snackBar.open(e.error?.message ?? 'The key could not be retired', 'OK', { duration: 6000 }),
        }));
  }

  /** Step-up and a second approver for every change of a wallet's keys. */
  private withDualControl(action: string, reason: string, target: string, targetBody: unknown,
                          run: (tokens: { stepUpToken: string; dualControlToken: string }) => void): void {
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

  copyAddress(): void {
    const addr = this.wallet()?.address;
    if (!addr) return;
    navigator.clipboard.writeText(addr).then(
      () => this.snackBar.open('Address copied', 'OK', { duration: 2000 }),
      () => this.snackBar.open('Could not copy the address', 'OK', { duration: 4000 }),
    );
  }

  isMainnet(b: WalletBalance): boolean {
    return b.chainIdentifier.toUpperCase().includes('MAINNET');
  }
}
