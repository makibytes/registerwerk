import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef, MAT_DIALOG_DATA } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { AlgorithmOverrideGrant } from '../../core/models';

/** Asks which broken algorithm to let sign again, why, and for how long. The server caps the length. */
@Component({
  selector: 'app-break-glass-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatSelectModule],
  styles: [`
    p.note { color: var(--rw-text-muted); font-size: 13px; }
    mat-form-field { width: 100%; }
  `],
  template: `
    <h2 mat-dialog-title>Open a break-glass window</h2>
    <mat-dialog-content>
      <p class="note">
        While the window is open, <strong>every</strong> signature of the algorithm goes through again, not only the one
        you have in mind. Open it as short as the protective work needs and close it afterwards. A second approver has to
        confirm.
      </p>
      <mat-form-field appearance="outline">
        <mat-label>Algorithm</mat-label>
        <mat-select [(ngModel)]="algorithm">
          @for (id of data.algorithms; track id) { <mat-option [value]="id">{{ id }}</mat-option> }
        </mat-select>
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>Reason</mat-label>
        <textarea matInput rows="2" maxlength="500" [(ngModel)]="reason" placeholder="Pause the affected tokens"></textarea>
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>Minutes</mat-label>
        <input matInput type="number" min="1" max="10080" [(ngModel)]="minutes">
        <mat-hint>The server refuses more than its configured maximum (24 hours unless changed).</mat-hint>
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!valid" (click)="submit()">Continue</button>
    </mat-dialog-actions>
  `,
})
export class BreakGlassDialogComponent {
  private readonly ref = inject(MatDialogRef<BreakGlassDialogComponent>);
  readonly data: { algorithms: string[] } = inject(MAT_DIALOG_DATA);
  algorithm = this.data.algorithms.length === 1 ? this.data.algorithms[0] : '';
  reason = '';
  minutes = 60;

  get valid(): boolean {
    return !!this.algorithm && !!this.reason.trim()
      && Number.isInteger(this.minutes) && this.minutes >= 1 && this.minutes <= 10080;
  }

  submit(): void {
    const grant: AlgorithmOverrideGrant = { algorithm: this.algorithm, reason: this.reason.trim(), minutes: this.minutes };
    this.ref.close(grant);
  }
}
