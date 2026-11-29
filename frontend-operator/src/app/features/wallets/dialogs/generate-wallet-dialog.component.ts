import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatRadioModule } from '@angular/material/radio';
import { OperatorWallet } from '../../../core/models';
import { CantonChainFieldComponent } from './canton-chain-field.component';

@Component({
  selector: 'app-generate-wallet-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatRadioModule, CantonChainFieldComponent],
  styles: [`
    h2 { margin: 0 0 4px; font-size: 17px; font-weight: 700; }
    .subtitle { font-size: 13px; color: var(--rw-text-muted); margin: 0 0 20px; }
    mat-form-field { width: 100%; }
    .type-row { display: flex; flex-wrap: wrap; gap: 20px; margin-bottom: 16px; align-items: center; }
    .type-label { font-size: 13px; color: var(--rw-text-secondary); margin-bottom: 4px; }
    .actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 8px; }
  `],
  template: `
    <div mat-dialog-title style="padding: 20px 24px 0">
      <h2>Generate New Wallet</h2>
      <p class="subtitle">A fresh keypair will be created and stored encrypted on the server.</p>
    </div>
    <mat-dialog-content style="padding: 0 24px 8px">
      <mat-form-field appearance="outline">
        <mat-label>Wallet name</mat-label>
        <input matInput [(ngModel)]="name" placeholder="e.g. Primary EVM" />
      </mat-form-field>
      <p class="type-label">Type</p>
      <div class="type-row">
        <mat-radio-group [(ngModel)]="type">
          <mat-radio-button value="EVM" style="margin-right: 16px">EVM (Ethereum / Polygon / Base)</mat-radio-button>
          <mat-radio-button value="SOLANA" style="margin-right: 16px">Solana</mat-radio-button>
          <mat-radio-button value="STARKNET" style="margin-right: 16px">Starknet</mat-radio-button>
          <mat-radio-button value="STELLAR" style="margin-right: 16px">Stellar</mat-radio-button>
          <mat-radio-button value="CANTON">Canton (Daml)</mat-radio-button>
        </mat-radio-group>
      </div>
      @if (type === 'CANTON') {
        <p class="subtitle">A new party is allocated on the Canton participant, which holds its keys.</p>
        <app-canton-chain-field [(chainConfigId)]="chainConfigId" />
      }
      @if (type === 'STELLAR') {
        <p class="subtitle">The account exists on chain once it has received XLM (Friendbot on testnet).</p>
      }
      @if (type === 'STARKNET') {
        <p class="subtitle">
          The address is the account contract's address under the configured account class. After setting the
          wallet as a Starknet chain's default, send STRK to the address and deploy the account.
        </p>
      }
    </mat-dialog-content>
    <mat-dialog-actions style="padding: 0 24px 20px">
      <div class="actions">
        <button type="button" mat-button mat-dialog-close>Cancel</button>
        <button type="button" mat-flat-button color="primary" [disabled]="!name.trim()" (click)="submit()">Generate</button>
      </div>
    </mat-dialog-actions>
  `,
})
export class GenerateWalletDialogComponent {
  private readonly dialogRef = inject(MatDialogRef<GenerateWalletDialogComponent>);

  name = '';
  type: OperatorWallet['type'] = 'EVM';
  chainConfigId?: string;

  submit() {
    if (!this.name.trim()) return;
    this.dialogRef.close({ name: this.name.trim(), type: this.type,
      chainConfigId: this.type === 'CANTON' ? this.chainConfigId : undefined });
  }
}
