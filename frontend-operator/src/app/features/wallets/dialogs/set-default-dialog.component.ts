import { Component, inject, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatDialogModule, MatDialogRef, MAT_DIALOG_DATA } from '@angular/material/dialog';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatRadioModule } from '@angular/material/radio';
import { ChainHealth } from '../../../core/models';
import { OperatorWallet, WalletRole, rolesFor } from '../../../core/models';
import { ChainService } from '../../../core/api/chain.service';

@Component({
  selector: 'app-set-default-dialog',
  standalone: true,
  imports: [CommonModule, FormsModule, MatButtonModule, MatCheckboxModule, MatDialogModule, MatProgressSpinnerModule, MatRadioModule],
  styles: [`
    h2 { margin: 0 0 4px; font-size: 17px; font-weight: 700; }
    .subtitle { font-size: 13px; color: var(--rw-text-muted); margin: 0 0 16px; }
    .chain-list { display: flex; flex-direction: column; gap: 8px; max-height: 300px; overflow-y: auto; }
    .chain-row { display: flex; align-items: center; gap: 10px; padding: 8px 12px; border-radius: 6px; border: 1px solid var(--rw-border); }
    .chain-type { font-size: 10px; font-weight: 700; padding: 1px 5px; border-radius: 3px; text-transform: uppercase; }
    .chain-type.evm { background: rgba(98,126,234,.12); color: #627EEA; }
    .chain-type.solana { background: rgba(153,69,255,.12); color: #9945FF; }
    .chain-type.starknet, .chain-type.stellar, .chain-type.canton { background: var(--rw-pending-bg); color: var(--rw-pending-fg); }
    .chain-name { font-size: 13px; font-weight: 500; color: var(--rw-text-primary); flex: 1; }
    .no-chains { font-size: 13px; color: var(--rw-text-muted); padding: 16px 0; text-align: center; }
    .no-chains.error { color: var(--rw-text-danger); }
    .actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 16px; }
    .role-block { margin: 0 0 16px; }
    .role-block h3 { font-size: 12px; font-weight: 700; letter-spacing: .4px; text-transform: uppercase; color: var(--rw-text-muted); margin: 0 0 6px; }
    .role-option { display: block; }
    .role-hint { font-size: 12px; color: var(--rw-text-muted); margin: 2px 0 0 36px; }
    .role-note { font-size: 12px; color: var(--rw-text-muted); margin: 8px 0 0; }
  `],
  template: `
    <div mat-dialog-title style="padding: 20px 24px 0">
      <h2>Set as default wallet</h2>
      <p class="subtitle">Select chains where "{{ data.wallet.name }}" will sign, and for which role.</p>
    </div>
    <mat-dialog-content style="padding: 0 24px 8px">
      @if (data.wallet.type !== 'CANTON') {
        <div class="role-block">
          <h3 id="role-heading">Role</h3>
          <mat-radio-group [(ngModel)]="role" aria-labelledby="role-heading">
            <mat-radio-button class="role-option" [value]="null">All roles of the chain</mat-radio-button>
            <p class="role-hint">Deployer, token owner, token agent{{ data.wallet.type === 'EVM' ? ', claim issuer, ecosystem operator' : '' }} and gas payer. Recommended: the deployed contracts bind deployer, owner and agent to one registry address.</p>
            @for (r of singleRoles; track r.role) {
              <mat-radio-button class="role-option" [value]="r.role">{{ r.label }} only</mat-radio-button>
              <p class="role-hint">{{ r.description }}</p>
            }
          </mat-radio-group>
          <p class="role-note">The deployer, token owner and token agent cannot be given to another wallet separately.</p>
        </div>
      }
      @if (loading()) {
        <div class="no-chains"><mat-spinner diameter="28" /></div>
      } @else if (loadError()) {
        <div class="no-chains error" role="alert">
          <p>Compatible chains could not be loaded.</p>
          <button mat-stroked-button type="button" (click)="loadChains()">Retry</button>
        </div>
      } @else if (compatibleChains().length === 0) {
        <p class="no-chains">No compatible chains found for {{ data.wallet.type }} wallets.</p>
      } @else {
        <div class="chain-list">
          @for (chain of compatibleChains(); track chain.id) {
            <div class="chain-row">
              <mat-checkbox [(ngModel)]="selection[chain.id]">
                <span class="chain-type" [class.evm]="chain.chainType === 'EVM'" [class.solana]="chain.chainType === 'SOLANA'" [class.starknet]="chain.chainType === 'STARKNET'" [class.stellar]="chain.chainType === 'STELLAR'" [class.canton]="chain.chainType === 'CANTON'">
                  {{ chain.chainType }}
                </span>
                <span class="chain-name">{{ chain.displayName }}</span>
                <span style="font-size:11px; color: var(--rw-text-muted)">{{ chain.networkType.toLowerCase() }}</span>
              </mat-checkbox>
            </div>
          }
        </div>
      }
    </mat-dialog-content>
    <mat-dialog-actions style="padding: 0 24px 20px">
      <div class="actions">
        <button type="button" mat-button mat-dialog-close>Cancel</button>
        <button type="button" mat-flat-button color="primary" [disabled]="loading() || loadError() || selectedCount === 0" (click)="submit()">Apply</button>
      </div>
    </mat-dialog-actions>
  `,
})
export class SetDefaultDialogComponent implements OnInit {
  private readonly dialogRef  = inject(MatDialogRef<SetDefaultDialogComponent>);
  private readonly chainService  = inject(ChainService);
  readonly data: { wallet: OperatorWallet } = inject(MAT_DIALOG_DATA);

  /** The roles one wallet can take on its own: those the deployed contracts do not bind to the registry address. */
  readonly singleRoles = rolesFor(this.data.wallet.type).filter(r => !r.registryBound);
  /** null = every role of the chain. */
  role: WalletRole | null = null;
  compatibleChains = signal<ChainHealth[]>([]);
  loading = signal(true);
  loadError = signal(false);
  selection: Record<string, boolean> = {};

  get selectedCount() { return Object.values(this.selection).filter(Boolean).length; }

  ngOnInit() {
    this.loadChains();
  }

  loadChains(): void {
    this.loading.set(true);
    this.loadError.set(false);
    this.chainService.getHealth().subscribe({
      next: (chains) => {
        const filtered = chains.filter(c => c.chainType === this.data.wallet.type);
        this.selection = Object.fromEntries(
          filtered.map(c => [c.id, this.data.wallet.defaultForChains.includes(c.id)]),
        );
        this.compatibleChains.set(filtered);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      },
    });
  }

  submit() {
    const selected = Object.entries(this.selection).filter(([, v]) => v).map(([k]) => k);
    this.dialogRef.close({ chainIds: selected, role: this.role });
  }
}
