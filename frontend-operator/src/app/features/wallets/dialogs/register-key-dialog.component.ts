import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef, MAT_DIALOG_DATA } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatRadioModule } from '@angular/material/radio';
import { RegisterKeyRequest } from '../../../core/api/wallet.service';
import { OperatorWallet } from '../../../core/models';

/** Post-quantum and hybrid signature algorithms an operator is most likely to record as a recovery key. */
const SUGGESTED = ['ml-dsa-65', 'ml-dsa-87', 'slh-dsa-sha2-128s', 'falcon-512', 'ed25519', 'ecdsa-secp256k1'];

@Component({
  selector: 'app-register-key-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatRadioModule],
  styles: [`
    p.note { color: var(--rw-text-muted); font-size: 13px; }
    .type-label { font-size: 13px; color: var(--rw-text-secondary); margin: 4px 0; }
    .row { display: flex; flex-wrap: wrap; gap: 16px; margin-bottom: 12px; }
    mat-form-field { width: 100%; }
  `],
  template: `
    <h2 mat-dialog-title>Record a key for {{ data.wallet.name }}</h2>
    <mat-dialog-content>
      <p class="note">Records a recovery or co-signer key beside the wallet's primary key. Nothing is generated here: a key in an HSM or KMS is named by its reference, a key held elsewhere (a cold recovery key) by its public key. A recorded key does not sign yet: that needs the chain's account model to verify it.</p>
      <mat-form-field appearance="outline">
        <mat-label>Algorithm</mat-label>
        <input matInput [(ngModel)]="keyType" [attr.list]="'wallet-key-algorithms'" placeholder="ml-dsa-65">
        <datalist id="wallet-key-algorithms">
          @for (id of suggested; track id) { <option [value]="id"></option> }
        </datalist>
        <mat-hint>An algorithm id of the crypto registry. A broken algorithm is refused.</mat-hint>
      </mat-form-field>
      <p class="type-label">Purpose</p>
      <mat-radio-group class="row" [(ngModel)]="role" aria-label="Purpose of the key">
        <mat-radio-button value="RECOVERY">Recovery</mat-radio-button>
        <mat-radio-button value="COSIGNER">Co-signer</mat-radio-button>
      </mat-radio-group>
      <p class="type-label">Where the private key lives</p>
      <mat-radio-group class="row" [(ngModel)]="custodyType" aria-label="Custody">
        <mat-radio-button value="EXTERNAL">Held elsewhere</mat-radio-button>
        <mat-radio-button value="KMS">Cloud KMS</mat-radio-button>
        <mat-radio-button value="PKCS11">PKCS#11 token</mat-radio-button>
      </mat-radio-group>
      @if (custodyType !== 'EXTERNAL') {
        <mat-form-field appearance="outline">
          <mat-label>Key reference</mat-label>
          <input matInput [(ngModel)]="keyRef">
        </mat-form-field>
      }
      <mat-form-field appearance="outline">
        <mat-label>Public key (hex){{ custodyType === 'EXTERNAL' ? '' : ' — optional' }}</mat-label>
        <input matInput [(ngModel)]="publicKey" placeholder="0x…">
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!valid" (click)="submit()">Record key</button>
    </mat-dialog-actions>
  `,
})
export class RegisterKeyDialogComponent {
  private readonly ref = inject(MatDialogRef<RegisterKeyDialogComponent>);
  readonly data: { wallet: OperatorWallet } = inject(MAT_DIALOG_DATA);
  readonly suggested = SUGGESTED;
  keyType = '';
  role: RegisterKeyRequest['role'] = 'RECOVERY';
  custodyType: RegisterKeyRequest['custodyType'] = 'EXTERNAL';
  keyRef = '';
  publicKey = '';

  get valid(): boolean {
    const hex = this.publicKey.trim().replace(/^0x/i, '');
    const hexOk = hex === '' ? this.custodyType !== 'EXTERNAL' : /^([0-9a-fA-F]{2})+$/.test(hex);
    const refOk = this.custodyType === 'EXTERNAL' || !!this.keyRef.trim();
    return /^[a-z0-9][a-z0-9-]{1,39}$/.test(this.keyType.trim()) && hexOk && refOk;
  }

  submit(): void {
    if (!this.valid) return;
    const body: RegisterKeyRequest = { keyType: this.keyType.trim(), custodyType: this.custodyType, role: this.role };
    if (this.custodyType !== 'EXTERNAL') body.keyRef = this.keyRef.trim();
    if (this.publicKey.trim()) body.publicKey = this.publicKey.trim();
    this.ref.close(body);
  }
}
