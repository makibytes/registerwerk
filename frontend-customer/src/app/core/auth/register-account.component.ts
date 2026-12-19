import { ChangeDetectorRef, Component, OnDestroy, OnInit, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { CompanyService } from '../api/company.service';

@Component({
  selector: 'app-register-account',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink, MatIconModule, MatProgressSpinnerModule],
  template: `
    <div class="page">
      <div class="card">
        <div class="eyebrow">Account invitation</div>
        <h1>Finish your registration</h1>
        <p class="intro">Set your password to activate your customer portal access.</p>

        @if (loading) {
          <div class="state-box"><mat-spinner diameter="30"></mat-spinner></div>
        } @else if (error) {
          <div class="state-box error-box">
            <mat-icon>error_outline</mat-icon>
            <span>{{ error }}</span>
          </div>
        } @else if (success) {
          <div class="state-box success-box">
            <mat-icon>check_circle</mat-icon>
            <span>Your account is ready. Redirecting to sign-in…</span>
          </div>
        } @else {
          <div class="account-chip">
            <mat-icon>mail</mat-icon>
            <span>{{ email }}</span>
          </div>

          <div class="field-group">
            <label for="name">Full name</label>
            <input id="name" [(ngModel)]="name" autocomplete="name" placeholder="Jane Smith" />
          </div>

          <div class="field-group">
            <label for="password">Password</label>
            <input id="password" [type]="hidePassword ? 'password' : 'text'" [(ngModel)]="password" minlength="8" maxlength="200" autocomplete="new-password" />
            <span class="field-hint">At least 8 characters.</span>
          </div>

          <button class="ghost-link" type="button" (click)="hidePassword = !hidePassword">
            {{ hidePassword ? 'Show password' : 'Hide password' }}
          </button>

          @if (submitError) {
            <div class="state-box error-box compact" role="alert">
              <mat-icon>error_outline</mat-icon>
              <span>{{ submitError }}</span>
            </div>
          }

          <button class="primary-btn" type="button" [disabled]="submitting || !name.trim() || password.length < 8" (click)="complete()">
            @if (submitting) {
              <mat-spinner diameter="18"></mat-spinner>
              Finishing…
            } @else {
              Complete registration
            }
          </button>
        }

        <p class="footer-copy">Already set up? <a routerLink="/login">Go to sign in</a></p>
      </div>
    </div>
  `,
  styles: [`
    .page {
      min-height: 100vh;
      display: grid;
      place-items: center;
      padding: 24px;
      background:
        radial-gradient(circle at top left, rgba(var(--rw-auth-teal-rgb), 0.14), transparent 30%),
        radial-gradient(circle at bottom right, rgba(var(--rw-auth-teal-deep-rgb), 0.18), transparent 26%),
        var(--rw-auth-slate-900);
    }

    .card {
      width: min(460px, 100%);
      padding: 32px;
      border-radius: 24px;
      background: rgba(var(--rw-auth-slate-900-rgb), 0.9);
      border: 1px solid rgba(var(--rw-auth-slate-400-rgb), 0.2);
      box-shadow: 0 24px 70px rgba(var(--rw-auth-slate-900-rgb), 0.5);
      color: var(--rw-auth-slate-200);
    }

    .eyebrow {
      font-size: 11px;
      font-weight: 700;
      letter-spacing: 0.18em;
      text-transform: uppercase;
      color: var(--rw-auth-teal-light);
      margin-bottom: 12px;
    }

    h1 {
      margin: 0;
      font-size: 30px;
      line-height: 1.05;
      letter-spacing: -0.05em;
    }

    .intro, .footer-copy {
      color: var(--rw-auth-slate-400);
      font-size: 14px;
    }

    .field-group {
      display: grid;
      gap: 8px;
      margin-top: 18px;
    }

    .field-group label {
      font-size: 12px;
      font-weight: 700;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      color: var(--rw-auth-slate-300);
    }

    .field-group input {
      width: 100%;
      border: 1px solid rgba(var(--rw-auth-slate-400-rgb), 0.2);
      border-radius: 14px;
      padding: 12px 14px;
      background: rgba(var(--rw-auth-slate-800-rgb), 0.95);
      color: var(--rw-auth-slate-50);
      font: inherit;
      outline: none;
    }

    .field-group input:focus {
      border-color: rgba(var(--rw-auth-teal-rgb), 0.55);
      box-shadow: 0 0 0 3px rgba(var(--rw-auth-teal-rgb), 0.14);
    }
    .field-hint { color: var(--rw-auth-slate-400); font-size: 12px; }

    .account-chip, .state-box {
      display: flex;
      align-items: center;
      gap: 10px;
      padding: 14px 16px;
      border-radius: 16px;
      margin-top: 20px;
    }

    .account-chip {
      background: rgba(var(--rw-auth-teal-500-rgb), 0.08);
      border: 1px solid rgba(var(--rw-auth-teal-rgb), 0.16);
      color: var(--rw-auth-teal-pale);
    }

    .state-box {
      justify-content: center;
      background: rgba(var(--rw-auth-slate-800-rgb), 0.9);
      border: 1px solid rgba(var(--rw-auth-slate-400-rgb), 0.18);
      color: var(--rw-auth-slate-200);
    }

    .state-box.compact { justify-content: flex-start; }
    .error-box { color: var(--rw-auth-red-200); border-color: rgba(var(--rw-auth-red-400-rgb), 0.28); background: rgba(var(--rw-auth-red-900-rgb), 0.18); }
    .success-box { color: var(--rw-auth-green-200); border-color: rgba(var(--rw-auth-green-400-rgb), 0.24); background: rgba(var(--rw-auth-green-900-rgb), 0.24); }

    .ghost-link {
      margin-top: 10px;
      border: none;
      background: none;
      padding: 0;
      color: var(--rw-auth-teal-light);
      font: inherit;
      cursor: pointer;
    }

    .primary-btn {
      width: 100%;
      margin-top: 22px;
      border: none;
      border-radius: 16px;
      padding: 14px 18px;
      background: linear-gradient(135deg, var(--rw-auth-teal) 0%, var(--rw-auth-teal-dark) 100%);
      color: white;
      font: inherit;
      font-weight: 800;
      display: flex;
      align-items: center;
      justify-content: center;
      gap: 10px;
      cursor: pointer;
    }

    .primary-btn:disabled {
      opacity: 0.55;
      cursor: not-allowed;
    }

    .footer-copy { margin-top: 18px; }
    .footer-copy a { color: var(--rw-auth-teal-light); text-decoration: none; }
  `]
})
export class RegisterAccountComponent implements OnInit, OnDestroy {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly companyService = inject(CompanyService);
  private readonly cdr = inject(ChangeDetectorRef);

  token = '';
  email = '';
  name = '';
  password = '';
  hidePassword = true;
  loading = true;
  submitting = false;
  success = false;
  error = '';
  submitError = '';
  private redirectTimer: ReturnType<typeof setTimeout> | null = null;

  ngOnInit(): void {
    this.token = this.route.snapshot.paramMap.get('token') ?? '';
    if (!this.token) {
      this.loading = false;
      this.error = 'This registration link is invalid or has expired.';
      return;
    }
    this.companyService.getRegistrationInfo(this.token).subscribe({
      next: (info) => {
        this.email = info.email;
        this.name = info.name ?? '';
        this.loading = false;
        this.cdr.markForCheck();
      },
      error: () => {
        this.loading = false;
        this.error = 'This registration link is invalid or has expired.';
        this.cdr.markForCheck();
      }
    });
  }

  complete(): void {
    const name = this.name.trim();
    if (this.submitting || !name || this.password.length < 8) return;
    this.submitting = true;
    this.submitError = '';
    this.companyService.completeRegistration(this.token, name, this.password).subscribe({
      next: () => {
        this.submitting = false;
        this.success = true;
        this.cdr.markForCheck();
        this.redirectTimer = setTimeout(() => this.router.navigate(['/login']), 2000);
      },
      error: (err) => {
        this.submitting = false;
        this.submitError = err?.error?.message ?? 'Registration could not be completed.';
        this.cdr.markForCheck();
      }
    });
  }

  ngOnDestroy(): void {
    if (this.redirectTimer) clearTimeout(this.redirectTimer);
  }
}
