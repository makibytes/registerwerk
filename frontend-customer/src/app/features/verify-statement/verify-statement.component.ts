import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import {
  RegisterStatementService,
  STATEMENT_OCCASIONS,
  StatementVerification,
} from '../../core/api/register-statement.service';

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Public: anyone holding a printed statement can ask the register whether it issued it. No sign-in. */
@Component({
  selector: 'app-verify-statement',
  standalone: true,
  imports: [CommonModule, FormsModule, MatButtonModule, MatFormFieldModule, MatIconModule, MatInputModule],
  template: `
    <main class="page">
      <div class="card">
        <h1>Check a register statement</h1>
        <p class="intro">
          Enter the verification number and the content digest printed at the foot of the statement. No sign-in is
          needed, and nothing about the holder is shown.
        </p>

        <form (ngSubmit)="check()">
          <mat-form-field appearance="outline">
            <mat-label>Verification number</mat-label>
            <input matInput name="id" [(ngModel)]="id" (ngModelChange)="reset()" autocomplete="off">
          </mat-form-field>
          <mat-form-field appearance="outline">
            <mat-label>Content digest</mat-label>
            <input matInput name="digest" [(ngModel)]="digest" (ngModelChange)="reset()" autocomplete="off">
          </mat-form-field>
          <button mat-flat-button color="primary" type="submit" data-testid="verify-submit"
                  [disabled]="checking || !id.trim() || !digest.trim()">
            {{ checking ? 'Checking…' : 'Check' }}
          </button>
        </form>

        <div role="status">
          @if (result?.match) {
            <div class="result match" data-testid="verify-match">
              <mat-icon>check_circle</mat-icon>
              <span>
                This register issued a statement with this number and content on
                {{ result?.issuedOn | date:'longDate' }} ({{ occasion }}). It confirms what was said then, not that the
                entry is unchanged since.
              </span>
            </div>
          } @else if (result) {
            <div class="result mismatch" data-testid="verify-mismatch">
              <mat-icon>cancel</mat-icon>
              <span>
                No statement of this register matches this number and digest. Check both for typing errors; if they are
                correct, do not rely on the document.
              </span>
            </div>
          } @else if (failed) {
            <div class="result mismatch">
              <mat-icon>error_outline</mat-icon>
              <span>The check could not be run. Please try again later.</span>
            </div>
          }
        </div>
      </div>
    </main>
  `,
  styles: [`
    .page { min-height: 100vh; display: grid; place-items: center; padding: 24px; background: var(--rw-bg); }
    .card { width: min(560px, 100%); padding: 32px; background: var(--rw-surface); border: 1px solid var(--rw-border); border-radius: 16px; }
    h1 { margin: 0 0 8px; font-size: 24px; }
    .intro { margin: 0 0 20px; font-size: 14px; color: var(--rw-text-secondary); }
    form { display: flex; flex-direction: column; gap: 4px; }
    .result { display: flex; gap: 10px; margin-top: 20px; font-size: 14px; }
    .result mat-icon { flex: 0 0 auto; }
    .result.match mat-icon { color: var(--rw-accent); }
    .result.mismatch mat-icon { color: var(--rw-text-danger); }
  `],
})
export class VerifyStatementComponent implements OnInit {
  private readonly service = inject(RegisterStatementService);
  private readonly route = inject(ActivatedRoute);
  private readonly cdr = inject(ChangeDetectorRef);

  id = '';
  digest = '';
  checking = false;
  failed = false;
  result: StatementVerification | null = null;

  ngOnInit(): void {
    const params = this.route.snapshot.queryParamMap;
    this.id = params.get('id') ?? '';
    this.digest = params.get('digest') ?? '';
    if (this.id && this.digest) this.check();
  }

  get occasion(): string {
    const trigger = this.result?.trigger;
    return trigger ? STATEMENT_OCCASIONS[trigger] : '';
  }

  reset(): void {
    this.result = null;
    this.failed = false;
  }

  check(): void {
    const id = this.id.trim();
    const digest = this.digest.trim();
    if (this.checking || !id || !digest) return;
    this.reset();
    // Something that cannot be a verification number gets the same answer as an unknown one.
    if (!UUID_PATTERN.test(id)) {
      this.result = { match: false, issuedOn: null, trigger: null };
      return;
    }
    this.checking = true;
    this.service.verify(id, digest).subscribe({
      next: (result) => {
        this.checking = false;
        this.result = result;
        this.cdr.markForCheck();
      },
      error: () => {
        this.checking = false;
        this.failed = true;
        this.cdr.markForCheck();
      },
    });
  }
}
