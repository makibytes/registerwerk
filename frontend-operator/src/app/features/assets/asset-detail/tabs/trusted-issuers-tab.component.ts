import { ChangeDetectorRef, Component, Input, OnChanges, SimpleChanges, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { Erc3643Service, TrustedIssuer } from '../../../../core/api/erc3643.service';
import { AddressComponent } from '../../../../shared/components/address.component';
import { AddIssuerDialogComponent, AddIssuerData } from '../add-issuer-dialog.component';
import { TAB_STYLES, errorText } from './tab-shared';

@Component({
  selector: 'app-trusted-issuers-tab',
  standalone: true,
  imports: [
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTableModule,
    AddressComponent,
    DatePipe,
  ],
  styles: [TAB_STYLES],
  template: `
    <div class="tab-content">
      <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:16px">
        <strong>Trusted Claim Issuers</strong>
        @if (canMutate) {
        <button type="button" mat-raised-button color="primary" (click)="openAddIssuerDialog()">
          <mat-icon>add</mat-icon> Add Issuer
        </button>
        }
      </div>
      @if (issuersLoading) {
        <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
      } @else {
        <table mat-table [dataSource]="trustedIssuers">
          <ng-container matColumnDef="address"><th mat-header-cell *matHeaderCellDef>Issuer Address</th><td mat-cell *matCellDef="let i"><app-address [address]="i.issuerAddress" /></td></ng-container>
          <ng-container matColumnDef="topics"><th mat-header-cell *matHeaderCellDef>Claim Topics</th><td mat-cell *matCellDef="let i">{{ i.claimTopics.join(', ') }}</td></ng-container>
          <ng-container matColumnDef="added"><th mat-header-cell *matHeaderCellDef>Added</th><td mat-cell *matCellDef="let i">{{ i.addedAt | date:'mediumDate' }}</td></ng-container>
          <ng-container matColumnDef="actions"><th mat-header-cell *matHeaderCellDef></th><td mat-cell *matCellDef="let i">@if (canMutate) { <button type="button" mat-icon-button color="warn" (click)="removeIssuer(i)"><mat-icon>delete</mat-icon></button> }</td></ng-container>
          <tr mat-header-row *matHeaderRowDef="issuerColumns"></tr>
          <tr mat-row *matRowDef="let row; columns: issuerColumns;"></tr>
        </table>
        @if (trustedIssuers.length === 0) {
          <p style="text-align:center;padding:24px;color:var(--rw-text-secondary)">No trusted issuers registered.</p>
        }
      }
    </div>
  `,
})
export class TrustedIssuersTabComponent implements OnChanges {
  @Input({ required: true }) assetId!: string;
  /** The deployment the actions go to. */
  @Input() deploymentId: string | null = null;
  /** The confirmed deployment whose issuers are listed; null when there is none. */
  @Input() suiteDeploymentId: string | null = null;
  @Input() canMutate = false;

  private readonly erc3643Service = inject(Erc3643Service);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  issuersLoading = false;
  trustedIssuers: TrustedIssuer[] = [];
  readonly issuerColumns = ['address', 'topics', 'added', 'actions'];

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['suiteDeploymentId'] && this.suiteDeploymentId) this.loadTrustedIssuers(this.suiteDeploymentId);
  }

  private loadTrustedIssuers(deploymentId: string): void {
    this.issuersLoading = true;
    this.erc3643Service.getTrustedIssuers(this.assetId, deploymentId).subscribe({
      next: (issuers) => { this.trustedIssuers = issuers ?? []; this.issuersLoading = false; this.cdr.markForCheck(); },
      error: () => { this.issuersLoading = false; this.cdr.markForCheck(); },
    });
  }

  openAddIssuerDialog(): void {
    const depId = this.deploymentId;
    if (!depId) return;
    this.dialog.open(AddIssuerDialogComponent, { width: '440px' })
      .afterClosed()
      .subscribe((data: AddIssuerData | undefined) => {
        if (!data) return;
        this.erc3643Service.addTrustedIssuer(this.assetId, depId, data).subscribe({
          next: () => {
            this.loadTrustedIssuers(depId);
            this.snackBar.open('Trusted issuer added.', 'OK', { duration: 2000 });
          },
          error: (err) => this.showActionError('Failed to add trusted issuer.', err),
        });
      });
  }

  removeIssuer(issuer: TrustedIssuer): void {
    const depId = this.deploymentId;
    if (!depId || !confirm(`Remove issuer ${issuer.issuerAddress}?`)) return;
    this.erc3643Service.removeTrustedIssuer(this.assetId, depId, issuer.id).subscribe({
      next: () => {
        this.trustedIssuers = this.trustedIssuers.filter(i => i.id !== issuer.id);
        this.cdr.markForCheck();
        this.snackBar.open('Trusted issuer removed.', 'OK', { duration: 2000 });
      },
      error: (err) => this.showActionError('Failed to remove trusted issuer.', err),
    });
  }

  private showActionError(fallback: string, error: { error?: { message?: string } }): void {
    this.snackBar.open(errorText(error, fallback), 'Dismiss', { duration: 5000 });
  }
}
