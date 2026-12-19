import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef, MAT_DIALOG_DATA } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { CapabilityStatus, ChainCapability, ChainCapabilityUpdate, accountModelLabel } from '../../core/models';

/** Edits one capability: its status, a note and, for a Starknet account, the class hash. */
@Component({
  selector: 'app-capability-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatSelectModule],
  styles: [`
    p.note { color: var(--rw-text-muted); font-size: 13px; }
    mat-form-field { width: 100%; }
    .mono { font-family: 'IBM Plex Mono', monospace; font-size: 12px; }
  `],
  template: `
    <h2 mat-dialog-title>{{ data.capability.chainDisplayName }}</h2>
    <mat-dialog-content>
      <p class="note">{{ modelLabel }} signing with <span class="mono">{{ data.capability.scheme }}</span></p>
      <mat-form-field appearance="outline">
        <mat-label>Status</mat-label>
        <mat-select [(ngModel)]="status">
          <mat-option value="ACTIVE" [disabled]="!data.capability.implemented">Active</mat-option>
          <mat-option value="PLANNED">Planned</mat-option>
          <mat-option value="POSSIBLE">Possible</mat-option>
          <mat-option value="DISABLED">Disabled</mat-option>
        </mat-select>
        @if (!data.capability.implemented) {
          <mat-hint>No adapter signs this pair yet, so it cannot be active.</mat-hint>
        }
      </mat-form-field>
      @if (data.capability.accountModel === 'STARKNET_ACCOUNT') {
        <mat-form-field appearance="outline">
          <mat-label>Account class hash</mat-label>
          <input matInput class="mono" [(ngModel)]="accountClassHash" maxlength="80" placeholder="0x…">
          <mat-hint>Empty uses the deployment-wide setting.</mat-hint>
        </mat-form-field>
      }
      <mat-form-field appearance="outline">
        <mat-label>Note</mat-label>
        <textarea matInput rows="2" maxlength="500" [(ngModel)]="note"></textarea>
      </mat-form-field>
      @if (status === 'DISABLED' && data.capability.status === 'ACTIVE') {
        <p class="note">A disabled account model cannot be made a default of this chain any more. Existing defaults stay.</p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button (click)="submit()">Continue</button>
    </mat-dialog-actions>
  `,
})
export class CapabilityDialogComponent {
  private readonly ref = inject(MatDialogRef<CapabilityDialogComponent>);
  readonly data: { capability: ChainCapability } = inject(MAT_DIALOG_DATA);
  readonly modelLabel = accountModelLabel(this.data.capability.accountModel);
  status: CapabilityStatus = this.data.capability.status;
  accountClassHash = this.data.capability.accountClassHash ?? '';
  note = this.data.capability.note ?? '';

  submit(): void {
    const update: ChainCapabilityUpdate = {
      status: this.status,
      accountClassHash: this.accountClassHash.trim() || null,
      note: this.note.trim() || null,
    };
    this.ref.close(update);
  }
}
