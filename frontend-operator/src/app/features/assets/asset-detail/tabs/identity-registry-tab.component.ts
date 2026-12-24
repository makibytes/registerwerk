import { ChangeDetectorRef, Component, Input, OnChanges, SimpleChanges, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Erc3643Service, IdentityRegistryEntry } from '../../../../core/api/erc3643.service';
import { AddressComponent } from '../../../../shared/components/address.component';
import { countryByNumeric } from '../../../../shared/iso3166';
import { RegisterInvestorDialogComponent, RegisterInvestorData } from '../register-investor-dialog.component';
import { TAB_STYLES, errorText, withDualControl } from './tab-shared';

@Component({
  selector: 'app-identity-registry-tab',
  standalone: true,
  imports: [
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTableModule,
    MatTooltipModule,
    AddressComponent,
  ],
  styles: [TAB_STYLES],
  template: `
    <div class="tab-content">
      <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:16px">
        <strong>Registered Investors</strong>
        @if (canMutate) {
        <button type="button" mat-raised-button color="primary" (click)="openRegisterInvestorDialog()">
          <mat-icon>person_add</mat-icon> Register Investor
        </button>
        }
      </div>
      @if (irLoading) {
        <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
      } @else {
        <table mat-table [dataSource]="identityRegistry">
          <ng-container matColumnDef="wallet"><th mat-header-cell *matHeaderCellDef>Wallet</th><td mat-cell *matCellDef="let e"><app-address [address]="e.walletAddress" /></td></ng-container>
          <ng-container matColumnDef="entity"><th mat-header-cell *matHeaderCellDef>Entity</th><td mat-cell *matCellDef="let e">{{ e.entityName || '—' }}</td></ng-container>
          <ng-container matColumnDef="identity"><th mat-header-cell *matHeaderCellDef>ONCHAINID</th><td mat-cell *matCellDef="let e"><app-address [address]="e.identityAddress" /></td></ng-container>
          <ng-container matColumnDef="country"><th mat-header-cell *matHeaderCellDef>Country</th><td mat-cell *matCellDef="let e">
            @if (e.countryCode) {
              {{ countryLabel(e.countryCode) }}
            } @else {
              <span style="display:inline-flex;align-items:center;gap:4px;color:var(--rw-text-warning)"
                    matTooltip="No country on file: while this token blocks any country, the compliance module rejects transfers to this wallet. Update the country on-chain (updateCountry).">
                <mat-icon style="font-size:18px;width:18px;height:18px">warning</mat-icon>Country missing
              </span>
            }
          </td></ng-container>
          <ng-container matColumnDef="verified">
            <th mat-header-cell *matHeaderCellDef>Verified</th>
            <td mat-cell *matCellDef="let e">
              <mat-icon [style.color]="e.verified ? 'green' : 'red'">{{ e.verified ? 'check_circle' : 'cancel' }}</mat-icon>
            </td>
          </ng-container>
          <ng-container matColumnDef="actions">
            <th mat-header-cell *matHeaderCellDef></th>
            <td mat-cell *matCellDef="let e">
              @if (canMutate) {
              <button type="button" mat-icon-button color="warn" (click)="removeInvestor(e)" [matTooltip]="'Remove from IdentityRegistry'">
                <mat-icon>person_remove</mat-icon>
              </button>
              }
            </td>
          </ng-container>
          <tr mat-header-row *matHeaderRowDef="irColumns"></tr>
          <tr mat-row *matRowDef="let row; columns: irColumns;"></tr>
        </table>
        @if (identityRegistry.length === 0) {
          <p style="text-align:center;padding:24px;color:var(--rw-text-secondary)">No investors registered yet.</p>
        }
      }
    </div>
  `,
})
export class IdentityRegistryTabComponent implements OnChanges {
  @Input({ required: true }) assetId!: string;
  /** The deployment the actions go to. */
  @Input() deploymentId: string | null = null;
  /** The confirmed deployment whose registry is listed; null when there is none. */
  @Input() suiteDeploymentId: string | null = null;
  @Input() chainConfigId = '';
  @Input() canMutate = false;

  private readonly erc3643Service = inject(Erc3643Service);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  irLoading = false;
  identityRegistry: IdentityRegistryEntry[] = [];
  readonly irColumns = ['wallet', 'entity', 'identity', 'country', 'verified', 'actions'];

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['suiteDeploymentId'] && this.suiteDeploymentId) this.loadIdentityRegistry(this.suiteDeploymentId);
  }

  countryLabel(code: number): string {
    const c = countryByNumeric(code);
    return c ? `${c.name} (${code})` : String(code);
  }

  loadIdentityRegistry(deploymentId: string): void {
    this.irLoading = true;
    this.erc3643Service.getIdentityRegistry(this.assetId, deploymentId).subscribe({
      next: (entries) => { this.identityRegistry = entries ?? []; this.irLoading = false; this.cdr.markForCheck(); },
      error: () => { this.irLoading = false; this.cdr.markForCheck(); },
    });
  }

  openRegisterInvestorDialog(): void {
    const depId = this.deploymentId;
    if (!depId) return;
    this.dialog.open(RegisterInvestorDialogComponent, { width: '440px', data: { chainConfigId: this.chainConfigId } })
      .afterClosed()
      .subscribe((body: RegisterInvestorData | undefined) => {
        if (!body) return;
        withDualControl(this.dialog, 'IDENTITY_REGISTRATION', `Register ${body.walletAddress}`, (tokens) =>
          this.erc3643Service.registerInvestor(this.assetId, depId, body, tokens).subscribe({
            next: () => {
              this.loadIdentityRegistry(depId);
              this.snackBar.open('Investor registered.', 'OK', { duration: 2000 });
            },
            error: (err) => this.showActionError('Failed to register investor.', err),
          }), `POST /api/v1/assets/${this.assetId}/erc3643/${depId}/identity-registry`, body);
      });
  }

  removeInvestor(entry: IdentityRegistryEntry): void {
    const depId = this.deploymentId;
    if (!depId) return;
    withDualControl(this.dialog, 'IDENTITY_REGISTRATION', `Remove ${entry.walletAddress} from the identity registry`, (tokens) =>
      this.erc3643Service.removeInvestor(this.assetId, depId, entry.id, tokens).subscribe({
        next: () => {
          this.loadIdentityRegistry(depId);
          this.snackBar.open('Investor removed.', 'OK', { duration: 2000 });
        },
        error: (err) => this.showActionError('Failed to remove investor.', err),
      }), `DELETE /api/v1/assets/${this.assetId}/erc3643/${depId}/identity-registry/${entry.id}`);
  }

  private showActionError(fallback: string, error: { error?: { message?: string } }): void {
    this.snackBar.open(errorText(error, fallback), 'Dismiss', { duration: 5000 });
  }
}
