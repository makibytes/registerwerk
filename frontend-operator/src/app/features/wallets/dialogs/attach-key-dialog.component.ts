import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatRadioModule } from '@angular/material/radio';
import { AttachKeyRequest } from '../../../core/api/wallet.service';

@Component({
  selector: 'app-attach-key-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatRadioModule],
  styles: [`
    p.note { color: var(--rw-text-muted); font-size: 13px; }
    .type-label { font-size: 13px; color: var(--rw-text-secondary); margin: 4px 0; }
    .row { display: flex; flex-wrap: wrap; gap: 16px; margin-bottom: 12px; }
    mat-form-field { width: 100%; }
  `],
  template: `
    <h2 mat-dialog-title>Attach Ed25519 key (Solana, Stellar)</h2>
    <mat-dialog-content>
      <p class="note">Register an existing Ed25519 key held in a PKCS#11 token or a cloud KMS as a Solana or Stellar wallet. The address is derived from its public key, one signing challenge proves the key signs for it, and the private key never leaves the custody. Starknet keys stay in an encrypted keystore: no HSM or KMS implements the STARK curve.</p>
      <mat-form-field appearance="outline"><mat-label>Wallet name</mat-label><input matInput [(ngModel)]="name"></mat-form-field>
      <p class="type-label">Chain type</p>
      <mat-radio-group class="row" [(ngModel)]="type" aria-label="Chain type">
        <mat-radio-button value="SOLANA">Solana</mat-radio-button>
        <mat-radio-button value="STELLAR">Stellar</mat-radio-button>
      </mat-radio-group>
      <p class="type-label">Custody</p>
      <mat-radio-group class="row" [(ngModel)]="custodyType" aria-label="Custody">
        <mat-radio-button value="KMS">Cloud KMS (Google Cloud or AWS)</mat-radio-button>
        <mat-radio-button value="PKCS11">PKCS#11 token</mat-radio-button>
      </mat-radio-group>
      <mat-form-field appearance="outline">
        <mat-label>{{ custodyType === 'KMS' ? 'KMS key reference' : 'PKCS#11 URI' }}</mat-label>
        <input matInput [(ngModel)]="keyReference"
               [placeholder]="custodyType === 'KMS' ? 'projects/…/cryptoKeyVersions/1 or an AWS KMS key id / ARN' : 'pkcs11:token=…;object=…'">
      </mat-form-field>
      @if (custodyType === 'PKCS11') {
        <mat-form-field appearance="outline">
          <mat-label>Public key (32 bytes, hex)</mat-label>
          <input matInput [(ngModel)]="publicKey" placeholder="0x…">
          <mat-hint>A PKCS#11 token does not report it; the challenge signature must verify against it.</mat-hint>
        </mat-form-field>
      } @else {
        <mat-form-field appearance="outline">
          <mat-label>Expected public key (optional)</mat-label>
          <input matInput [(ngModel)]="publicKey" placeholder="0x…">
          <mat-hint>The KMS reports it; if given, it must match.</mat-hint>
        </mat-form-field>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!valid" (click)="submit()">Verify & attach</button>
    </mat-dialog-actions>
  `,
})
export class AttachKeyDialogComponent {
  private readonly ref = inject(MatDialogRef<AttachKeyDialogComponent>);
  name = '';
  type: AttachKeyRequest['type'] = 'SOLANA';
  custodyType: AttachKeyRequest['custodyType'] = 'KMS';
  keyReference = '';
  publicKey = '';

  get valid(): boolean {
    const key = this.publicKey.trim();
    const keyOk = key === '' ? this.custodyType === 'KMS' : /^(0x)?[0-9a-fA-F]{64}$/.test(key);
    return !!this.name.trim() && !!this.keyReference.trim() && keyOk;
  }

  submit(): void {
    if (!this.valid) return;
    const body: AttachKeyRequest = {
      name: this.name.trim(), type: this.type, custodyType: this.custodyType, keyReference: this.keyReference.trim(),
    };
    if (this.publicKey.trim()) body.publicKey = this.publicKey.trim();
    this.ref.close(body);
  }
}
