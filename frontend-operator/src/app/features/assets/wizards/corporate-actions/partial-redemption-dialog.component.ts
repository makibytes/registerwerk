import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { AbstractControl, FormBuilder, ReactiveFormsModule, ValidationErrors, Validators } from '@angular/forms';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { DatePipe, DecimalPipe } from '@angular/common';

export interface PartialRedemptionDialogData {
  /** What a unit is still owed. */
  outstandingNominal: number;
  currency: string;
  /** The coupon dates before maturity on which a repayment can be paid. */
  paymentDates: string[];
}

export interface PartialRedemptionProposal {
  paymentDate: string;
  amountPerUnit: number;
  notes?: string;
}

/**
 * Collects the registry's proposal to repay part of a bond's nominal. The caller asks for step-up and files it;
 * a second registry admin approves it like any other proposal.
 */
@Component({
  selector: 'app-partial-redemption-dialog',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule, MatDialogModule, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule,
    DatePipe, DecimalPipe],
  template: `
    <h2 mat-dialog-title>Partial redemption</h2>
    <mat-dialog-content>
      <p class="intro">
        Repays part of the nominal of every unit on a coupon date. A unit is still owed
        <strong>{{ data.outstandingNominal | number:'1.0-8' }} {{ data.currency }}</strong>. A second registry
        administrator approves the proposal; the nominal drops when the action is settled, and later coupons are calculated on the rest.
      </p>
      <form [formGroup]="form" class="fields">
        <mat-form-field appearance="outline">
          <mat-label>Payment date</mat-label>
          <mat-select formControlName="paymentDate">
            @for (date of data.paymentDates; track date) {
              <mat-option [value]="date">{{ date | date:'dd MMM yyyy' }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Amount per unit ({{ data.currency }})</mat-label>
          <input matInput type="number" min="0" step="0.01" formControlName="amountPerUnit" />
          @if (form.controls.amountPerUnit.hasError('outOfRange')) {
            <mat-error>More than zero and less than what a unit is still owed</mat-error>
          }
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Notes (optional)</mat-label>
          <textarea matInput rows="2" maxlength="2000" formControlName="notes"></textarea>
        </mat-form-field>
      </form>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button color="primary" [disabled]="form.invalid" (click)="submit()">Propose</button>
    </mat-dialog-actions>
  `,
  styles: [`
    .intro { font-size: .8125rem; color: var(--rw-text-secondary); margin: 0 0 12px; }
    .fields { display: flex; flex-direction: column; }
  `],
})
export class PartialRedemptionDialogComponent {
  readonly data = inject<PartialRedemptionDialogData>(MAT_DIALOG_DATA);
  private readonly dialogRef = inject(MatDialogRef<PartialRedemptionDialogComponent, PartialRedemptionProposal>);
  private readonly fb = inject(FormBuilder);

  readonly form = this.fb.group({
    paymentDate: ['', Validators.required],
    amountPerUnit: [null as number | null, [Validators.required, (c: AbstractControl) => this.inRange(c)]],
    notes: [''],
  });

  private inRange(control: AbstractControl): ValidationErrors | null {
    const amount = control.value as number | null;
    return amount === null || (amount > 0 && amount < this.data.outstandingNominal) ? null : { outOfRange: true };
  }

  submit(): void {
    const value = this.form.getRawValue();
    this.dialogRef.close({
      paymentDate: value.paymentDate!,
      amountPerUnit: value.amountPerUnit!,
      notes: value.notes?.trim() || undefined,
    });
  }
}
