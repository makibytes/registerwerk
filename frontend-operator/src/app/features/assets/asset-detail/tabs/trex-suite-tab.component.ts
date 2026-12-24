import { ChangeDetectorRef, Component, Input, OnChanges, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { Erc3643Service, Erc3643Suite } from '../../../../core/api/erc3643.service';
import { AddressComponent } from '../../../../shared/components/address.component';
import { TAB_STYLES } from './tab-shared';

@Component({
  selector: 'app-trex-suite-tab',
  standalone: true,
  imports: [
    MatIconModule,
    MatProgressSpinnerModule,
    AddressComponent,
    DatePipe,
  ],
  styles: [TAB_STYLES],
  template: `
    <div class="tab-content">
      @if (suiteLoading) {
        <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
      } @else if (suite) {
        <div style="display:flex;align-items:center;gap:8px;margin-bottom:16px">
          <mat-icon style="color:var(--rw-text-info)">verified_user</mat-icon>
          <strong>T-REX Suite</strong>
        </div>
        <div class="field-grid">
          <div class="field-item"><div class="field-label">Token Contract</div><div class="field-value"><app-address [address]="suite.tokenAddress" /></div></div>
          <div class="field-item"><div class="field-label">Identity Registry</div><div class="field-value"><app-address [address]="suite.identityRegistryAddress" /></div></div>
          <div class="field-item"><div class="field-label">Identity Registry Storage</div><div class="field-value"><app-address [address]="suite.identityRegistryStorage" /></div></div>
          <div class="field-item"><div class="field-label">Modular Compliance</div><div class="field-value"><app-address [address]="suite.complianceAddress" /></div></div>
          <div class="field-item"><div class="field-label">Claim Topics Registry</div><div class="field-value"><app-address [address]="suite.claimTopicsRegistry" /></div></div>
          <div class="field-item"><div class="field-label">Trusted Issuers Registry</div><div class="field-value"><app-address [address]="suite.trustedIssuersRegistry" /></div></div>
          <div class="field-item"><div class="field-label">Deployed</div><div class="field-value">{{ suite.createdAt | date:'medium' }}</div></div>
        </div>
      } @else {
        <p style="text-align:center;padding:24px;color:var(--rw-text-secondary)">No T-REX suite found for this deployment.</p>
      }
    </div>
  `,
})
export class TrexSuiteTabComponent implements OnChanges {
  @Input({ required: true }) assetId!: string;
  /** The confirmed deployment the suite belongs to; null when there is none. */
  @Input() suiteDeploymentId: string | null = null;

  private readonly erc3643Service = inject(Erc3643Service);
  private readonly cdr = inject(ChangeDetectorRef);

  suiteLoading = false;
  suite: Erc3643Suite | null = null;

  ngOnChanges(): void {
    if (!this.suiteDeploymentId) return;
    this.suiteLoading = true;
    this.erc3643Service.getSuite(this.assetId, this.suiteDeploymentId).subscribe({
      next: (s) => { this.suite = s; this.suiteLoading = false; this.cdr.markForCheck(); },
      error: () => { this.suiteLoading = false; this.cdr.markForCheck(); },
    });
  }
}
