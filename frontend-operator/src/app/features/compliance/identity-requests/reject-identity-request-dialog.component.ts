import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';

/** Collects the reason shown to the company whose request is turned down. */
@Component({
  selector: 'app-reject-identity-request-dialog',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ReactiveFormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule],
  template: `
    <h2 mat-dialog-title>Reject wallet registration</h2>
    <mat-dialog-content>
      <p>{{ data.company }} will see this reason.</p>
      <mat-form-field appearance="outline" style="width:100%">
        <mat-label>Reason</mat-label>
        <textarea matInput [formControl]="reason" rows="3" maxlength="1000"
                  data-testid="reject-identity-reason"></textarea>
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-raised-button color="warn" data-testid="reject-identity-confirm"
              [disabled]="!reason.value.trim()" (click)="submit()">Reject</button>
    </mat-dialog-actions>
  `,
})
export class RejectIdentityRequestDialogComponent {
  readonly data = inject<{ company: string }>(MAT_DIALOG_DATA);
  private readonly dialogRef = inject(MatDialogRef<RejectIdentityRequestDialogComponent, string>);
  readonly reason = new FormControl('', { nonNullable: true, validators: [Validators.required] });

  submit(): void {
    const reason = this.reason.value.trim();
    if (reason) this.dialogRef.close(reason);
  }
}
