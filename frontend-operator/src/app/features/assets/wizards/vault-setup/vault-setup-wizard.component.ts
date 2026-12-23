import {
  ChangeDetectionStrategy, ChangeDetectorRef, Component, inject
} from '@angular/core';
import { FormBuilder, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { MatIconModule } from '@angular/material/icon';
import { MatStepperModule } from '@angular/material/stepper';
import { MatSnackBar } from '@angular/material/snack-bar';
import { AssetService } from '../../../../core/api/asset.service';
import { Asset } from '../../../../core/models';

@Component({
  selector: 'app-vault-setup-wizard',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ReactiveFormsModule, MatButtonModule, MatFormFieldModule,
    MatSelectModule, MatIconModule, MatStepperModule,
  ],
  template: `
    <div class="vault-wizard">
      <header class="vault-header">
        <span class="badge">TOKENIZED VAULT</span>
        <h1 class="vault-title">New Vault</h1>
        <p class="vault-sub">Configure a tokenized fund or bond vault</p>
      </header>

      @if (loadError) {
        <p class="vault-note" role="alert">The asset could not be loaded.</p>
      } @else if (asset && !vaultType) {
        <p class="vault-note" role="note">
          {{ asset.name }} is a {{ asset.tokenStandard }} asset. Only ERC-4626 and ERC-7540 assets are deployed as vaults.
        </p>
      } @else if (vaultType) {
        <mat-stepper linear class="vault-stepper">

          <mat-step label="Parameters">
            <div class="step-body">
              <h2 class="step-h">Vault parameters</h2>
              <p class="vault-note">
                <span class="mono">{{ vaultType }}</span>:
                {{ vaultType === 'ERC4626'
                  ? 'deposits and redemptions settle at once at the current NAV.'
                  : 'investors file requests, which the operator fulfils after the NAV strike.' }}
              </p>
              <form [formGroup]="form" class="form-grid">
                <mat-form-field appearance="outline" class="field-full">
                  <mat-label>Underlying asset (ERC-20 the vault takes deposits in)</mat-label>
                  <mat-select formControlName="underlyingAssetId">
                    @for (candidate of underlyingAssets; track candidate.id) {
                      <mat-option [value]="candidate.id">{{ candidate.name }} · {{ candidate.assetNumber }}</mat-option>
                    }
                  </mat-select>
                  <mat-hint>It must already be deployed on the chain and network below.</mat-hint>
                </mat-form-field>

                <mat-form-field appearance="outline">
                  <mat-label>Chain</mat-label>
                  <mat-select formControlName="chain">
                    <mat-option value="ETHEREUM">Ethereum</mat-option>
                    <mat-option value="POLYGON">Polygon</mat-option>
                    <mat-option value="BASE">Base</mat-option>
                    <mat-option value="ARBITRUM">Arbitrum</mat-option>
                  </mat-select>
                </mat-form-field>

                <mat-form-field appearance="outline">
                  <mat-label>Network</mat-label>
                  <mat-select formControlName="network">
                    <mat-option value="TESTNET">Testnet</mat-option>
                    <mat-option value="MAINNET">Mainnet</mat-option>
                  </mat-select>
                </mat-form-field>
              </form>
              <div class="step-actions">
                <button type="button" mat-flat-button class="btn-primary" [disabled]="form.invalid" matStepperNext>
                  Review <mat-icon>arrow_forward</mat-icon>
                </button>
              </div>
            </div>
          </mat-step>

          <mat-step label="Deploy">
            <div class="step-body">
              <h2 class="step-h">Review &amp; deploy</h2>
              <div class="review-card">
                <div class="rv-row"><span>Asset</span><span>{{ asset?.name }}</span></div>
                <div class="rv-row"><span>Standard</span><span class="mono">{{ vaultType }}</span></div>
                <div class="rv-row"><span>Underlying</span><span>{{ underlyingName }}</span></div>
                <div class="rv-row"><span>Chain</span><span class="mono">{{ form.get('chain')?.value }}</span></div>
                <div class="rv-row"><span>Network</span><span class="mono">{{ form.get('network')?.value }}</span></div>
              </div>
              <div class="step-actions">
                <button type="button" mat-stroked-button matStepperPrevious class="btn-back">Back</button>
                <button type="button" mat-flat-button class="btn-deploy" [disabled]="deploying" (click)="deploy()">
                  @if (deploying) {
                    <span class="spinner"></span> Deploying…
                  } @else {
                    <ng-container><mat-icon>rocket_launch</mat-icon> Deploy vault</ng-container>
                  }
                </button>
              </div>
            </div>
          </mat-step>

        </mat-stepper>
      }
    </div>
  `,
  styles: [`
    :host {
      display: block;
      --accent: var(--rw-accent);
      --surface: var(--rw-surface);
      --border: var(--rw-border);
    }

    .vault-wizard { max-width: 720px; margin: 0 auto; padding: 2rem 1.5rem; }

    .vault-header { margin-bottom: 2rem; }

    .badge {
      font-family: 'IBM Plex Mono', monospace;
      font-size: .625rem;
      letter-spacing: .2em;
      color: var(--accent);
      background: var(--rw-accent-subtle);
      border: 1px solid var(--border);
      border-radius: 2px;
      padding: .2rem .625rem;
    }

    .vault-title {
      font-family: 'Manrope Variable', sans-serif;
      font-size: 2rem;
      font-weight: 800;
      color: var(--rw-text-primary);
      margin: .75rem 0 .25rem;
    }

    .vault-sub { color: var(--rw-text-secondary); font-size: .875rem; margin: 0; }

    .vault-stepper { background: transparent; }

    .vault-note { color: var(--rw-text-secondary); font-size: .875rem; margin: 0 0 1rem; }
    .mono { font-family: 'IBM Plex Mono', monospace; }
    .step-body { padding: 1.5rem 0; }

    .step-h {
      font-family: 'Manrope Variable', sans-serif;
      font-size: 1.125rem;
      font-weight: 700;
      color: var(--rw-text-primary);
      margin: 0 0 1.25rem;
    }









    .form-grid {
      display: grid;
      grid-template-columns: 1fr 1fr;
      gap: 0 1rem;
    }

    .field-full { grid-column: 1 / -1; }

    .review-card {
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 8px;
      padding: 1.25rem;
      margin-bottom: 1.5rem;
    }

    .rv-row {
      display: flex;
      justify-content: space-between;
      padding: .5rem 0;
      border-bottom: 1px solid var(--rw-border-subtle);
      font-size: .875rem;
    }

    .rv-row:last-child { border-bottom: none; }
    .rv-row > :first-child { color: var(--rw-text-secondary); }
    .rv-row > :last-child { color: var(--rw-text-primary); }

    .mono { font-family: 'IBM Plex Mono', monospace; }

    .step-actions {
      display: flex;
      justify-content: flex-end;
      gap: .75rem;
      margin-top: 1.5rem;
    }

    .btn-primary {
      background: var(--accent) !important;
      color: var(--rw-accent-contrast) !important;
      font-weight: 700;
    }

    .btn-primary:disabled { opacity: .5; }

    .btn-back { color: var(--rw-text-secondary); border-color: var(--border); }

    .btn-deploy {
      background: #dc2626 !important;
      color: #fff !important;
      font-weight: 700;
      display: flex;
      align-items: center;
      gap: .5rem;
    }

    .btn-deploy:disabled { opacity: .5; }

    .spinner {
      width: 1rem; height: 1rem;
      border: 2px solid rgba(255,255,255,.3);
      border-top-color: #fff;
      border-radius: 50%;
      animation: spin .6s linear infinite;
      display: inline-block;
    }

    @keyframes spin { to { transform: rotate(360deg); } }

    ::ng-deep .mat-mdc-form-field .mdc-notched-outline__leading,
    ::ng-deep .mat-mdc-form-field .mdc-notched-outline__notch,
    ::ng-deep .mat-mdc-form-field .mdc-notched-outline__trailing { border-color: var(--border) !important; }
    ::ng-deep .mat-mdc-form-field input,
    ::ng-deep .mat-mdc-form-field .mat-mdc-select-value-text { color: var(--rw-text-primary) !important; }
    ::ng-deep .mat-mdc-form-field .mat-mdc-floating-label { color: var(--rw-text-secondary) !important; }
    ::ng-deep .mat-mdc-form-field.mat-focused .mat-mdc-floating-label { color: var(--accent) !important; }
    ::ng-deep .mat-step-header .mat-step-icon-selected { background-color: var(--accent) !important; }
    ::ng-deep .mat-step-header .mat-step-icon { background-color: var(--rw-surface-soft); }
  `]
})
export class VaultSetupWizardComponent {
  private readonly assetService = inject(AssetService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly fb = inject(FormBuilder);

  private readonly assetId = this.route.snapshot.paramMap.get('id') ?? '';

  asset: Asset | null = null;
  /** The asset's own standard when it is a vault: the backend deploys that, nothing chosen here. */
  vaultType: 'ERC4626' | 'ERC7540' | null = null;
  underlyingAssets: Asset[] = [];
  loadError = false;
  deploying = false;

  readonly form: FormGroup = this.fb.group({
    underlyingAssetId: ['', Validators.required],
    chain: ['ETHEREUM', Validators.required],
    network: ['TESTNET', Validators.required],
  });

  constructor() {
    this.assetService.getAsset(this.assetId).subscribe({
      next: (asset) => {
        this.asset = asset;
        this.vaultType = asset.tokenStandard === 'ERC4626' || asset.tokenStandard === 'ERC7540' ? asset.tokenStandard : null;
        this.cdr.markForCheck();
      },
      error: () => { this.loadError = true; this.cdr.markForCheck(); },
    });
    this.assetService.getAssets({ tokenStandard: 'ERC20', size: 200 }).subscribe({
      next: (page) => { this.underlyingAssets = page.content; this.cdr.markForCheck(); },
      error: () => this.snackBar.open('The ERC-20 assets could not be loaded.', 'Dismiss', { duration: 6000 }),
    });
  }

  get underlyingName(): string {
    return this.underlyingAssets.find((a) => a.id === this.form.value.underlyingAssetId)?.name ?? '';
  }

  deploy(): void {
    this.deploying = true;
    this.cdr.markForCheck();

    this.assetService.deployAsset(this.assetId, this.form.getRawValue()).subscribe({
      next: () => {
        this.snackBar.open('Vault deployment initiated', 'Dismiss', { duration: 4000 });
        this.router.navigate(['/assets', this.assetId]);
      },
      error: (err) => {
        this.snackBar.open(err?.error?.message ?? 'Deployment failed', 'Dismiss', { duration: 6000 });
        this.deploying = false;
        this.cdr.markForCheck();
      },
    });
  }
}
