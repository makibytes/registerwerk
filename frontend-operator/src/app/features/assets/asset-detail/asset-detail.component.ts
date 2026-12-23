import { SlotService } from '../../../core/api/slot.service';
import { ChangeDetectorRef, Component, OnInit, Input, ViewChild, inject } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { MatTabGroup, MatTabsModule } from '@angular/material/tabs';
import { MatCardModule } from '@angular/material/card';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatTableModule } from '@angular/material/table';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatDividerModule } from '@angular/material/divider';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatTooltipModule } from '@angular/material/tooltip';
import { MatSnackBar } from '@angular/material/snack-bar';
import { FormsModule } from '@angular/forms';
import { DatePipe, DecimalPipe } from '@angular/common';
import { MatChipsModule } from '@angular/material/chips';
import { MatDialogModule, MatDialog } from '@angular/material/dialog';
import { AddressComponent } from '../../../shared/components/address.component';
import { AssetService } from '../../../core/api/asset.service';
import {
  Erc3643Service, Erc3643Suite, IdentityRegistryEntry, ComplianceStatus,
  TrustedIssuer, ClaimTopic,
} from '../../../core/api/erc3643.service';
import { ConfidentialService } from '../../../core/api/confidential.service';
import { MintControlService, MintControlRule, RuleType } from '../../../core/api/mint-control.service';
import { GasSponsorshipService, GasSponsorshipPolicy, GasSponsor, GasSponsorshipOnchainStatus } from '../../../core/api/gas-sponsorship.service';
import { VaultService } from '../../../core/api/vault.service';
import { VaultRequestsComponent } from '../wizards/vault-requests/vault-requests.component';
import { NavStrikeComponent } from '../wizards/nav-strike/nav-strike.component';
import { SlotAdminComponent } from '../wizards/slot-admin/slot-admin.component';
import { CorporateActionsComponent } from '../wizards/corporate-actions/corporate-actions.component';
import { CouponScheduleComponent } from '../wizards/coupon-schedule/coupon-schedule.component';
import { RegisterInspectionsComponent } from '../wizards/register-inspections/register-inspections.component';
import { RegisterEntriesComponent } from '../wizards/register-entries/register-entries.component';
import { SubscriptionOrdersComponent } from '../wizards/subscription-orders/subscription-orders.component';
import { InvestorLimitsComponent } from '../wizards/investor-limits/investor-limits.component';
import { RegisterTransferComponent } from '../wizards/register-transfer/register-transfer.component';
import { SolanaAdminComponent } from '../wizards/solana-admin/solana-admin.component';
import { BulkErc3643OpsComponent } from '../wizards/bulk-erc3643-ops/bulk-erc3643-ops.component';
import { BOND_STANDARD_CHAINS } from '../wizards/bond-issuance/bond-issuance-wizard.component';
import { ForceGrantsComponent } from '../wizards/force-grants/force-grants.component';
import {
  Asset, AssetDeployment, AssetDocument, AssetHolder,
  KycComplianceResponse, VAULT_STANDARDS, TokenTransferResponse,
} from '../../../core/models';

import { StatusBadgeComponent, ChainNamePipe, DataTableComponent, TableColumn, downloadBlob } from '@registerwerk/ui';
import { PageEvent } from '@angular/material/paginator';
import { RegisterInvestorDialogComponent, RegisterInvestorData } from './register-investor-dialog.component';
import { HolderSyncBannerComponent } from './holder-sync-banner.component';
import { AddIssuerDialogComponent, AddIssuerData } from './add-issuer-dialog.component';
import { AddClaimTopicDialogComponent, AddClaimTopicData } from './add-claim-topic-dialog.component';
import { TransactionService, TxRecord } from '../../../core/api/transaction.service';
import { AddressPickerDialogComponent, AddressPickerDialogData } from '../../../shared/components/address-picker-dialog.component';
import { ConfidentialViewerPanelComponent } from '../../../shared/components/confidential-viewer-panel/confidential-viewer-panel.component';
import { countryByNumeric } from '../../../shared/iso3166';
import { AuthService } from '../../../core/auth/auth.service';
import { AsyncSectionStatus } from '../../../core/async/async-section';
import { StepUpDialogComponent, StepUpDialogResult } from '../../../shared/components/step-up/step-up-dialog.component';
import { RegisterStatementService } from '../../../core/api/register-statement.service';
import { DualControlTokens } from '../../../core/api/dual-control-headers';
import { RedeemAssetDialogComponent, RedeemAssetDialogResult } from './redeem-asset-dialog.component';

@Component({
  selector: 'app-asset-detail',
  standalone: true,
  imports: [
    RouterLink,
    MatTabsModule,
    MatCardModule,
    MatButtonModule,
    MatIconModule,
    MatTableModule,
    MatProgressSpinnerModule,
    MatDividerModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    MatTooltipModule,
    FormsModule,
    MatChipsModule,
    MatDialogModule,
    AddressComponent,
    StatusBadgeComponent,
    ChainNamePipe,
    DataTableComponent,
    DatePipe,
    DecimalPipe,
    VaultRequestsComponent,
    NavStrikeComponent,
    SlotAdminComponent,
    CorporateActionsComponent, CouponScheduleComponent,
    RegisterInspectionsComponent,
    SubscriptionOrdersComponent,
    RegisterEntriesComponent,
    InvestorLimitsComponent,
    RegisterTransferComponent,
    SolanaAdminComponent,
    BulkErc3643OpsComponent,
    ForceGrantsComponent,
    ConfidentialViewerPanelComponent,
    HolderSyncBannerComponent,
  ],

  styles: [`
    .unit-note { color: var(--rw-text-secondary); }
    .back-row { margin-bottom: 12px; }
    .freeze-banner { margin: 0 0 12px; padding: 10px 14px; border-radius: 6px; font-size: 13px;
      background: var(--rw-pending-bg); color: var(--rw-pending-fg); }

    .asset-header {
      display: flex;
      align-items: flex-start;
      justify-content: space-between;
      margin-bottom: 20px;

      .asset-title {
        h2 { margin: 0 0 4px; font-size: 22px; font-weight: 500; }
        .asset-number { color: var(--rw-text-secondary); font-size: 13px; font-family: monospace; }
      }

      .asset-actions { display: flex; gap: 8px; flex-wrap: wrap; }
    }

    .field-grid {
      display: grid;
      grid-template-columns: 1fr 1fr;
      gap: 8px 24px;
      @media (max-width: 600px) { grid-template-columns: 1fr; }
    }

    .field-item {
      padding: 12px 0;
      border-bottom: 1px solid var(--rw-border);

      .field-label {
        font-size: 12px;
        color: var(--rw-text-muted);
        text-transform: uppercase;
        letter-spacing: 0.5px;
        margin-bottom: 4px;
      }
      .field-value { font-size: 14px; color: var(--rw-text-primary); }
    }

    .tab-content { padding-top: 20px; }

    table { width: 100%; }

    .outcome-badge { font-weight: 600; font-size: 12px; }
    .mint-form {
      max-width: 480px;
      display: flex;
      flex-direction: column;
      gap: 12px;
      margin-bottom: 24px;

      .form-row {
        display: flex;
        gap: 12px;
        align-items: flex-start;
        mat-form-field { flex: 1; }
      }
    }

    .spinner-wrap { display: flex; justify-content: center; padding: 40px; }

    .request-error {
      display: grid;
      justify-items: center;
      gap: 12px;
      padding: 40px 20px;
      color: var(--rw-text-danger);
      text-align: center;
    }

    .jurisdiction-badge {
      font-size: 11px; font-weight: 600; padding: 2px 8px; border-radius: 4px;
      background: rgba(99,102,241,0.12); color: #6366f1;
      border: 1px solid rgba(99,102,241,0.25); margin-left: 6px; vertical-align: middle;
    }

    .compliance-row {
      display: flex; align-items: center; gap: 8px;
      font-size: 12px; padding: 5px 0; border-bottom: 1px solid var(--rw-border);
      .comp-icon { font-size: 14px; flex-shrink: 0; }
      .comp-name { flex: 1; font-weight: 500; }
      .comp-note { color: var(--rw-text-muted); font-size: 11px; }
    }

    .termsheet-header {
      display: flex;
      align-items: center;
      gap: 12px;
      margin-bottom: 16px;

      h3 { margin: 0; font-size: 15px; font-weight: 600; flex: 1; }
    }

    .termsheet-warning {
      display: flex;
      align-items: center;
      gap: 10px;
      padding: 12px 16px;
      border-radius: 6px;
      border-left: 3px solid var(--rw-text-warning);
      background: rgba(245,158,11,0.07);
      color: var(--rw-text-secondary);
      font-size: 13px;
      margin-bottom: 16px;

      mat-icon { color: var(--rw-text-warning); flex-shrink: 0; }
    }

    .source-badge {
      display: inline-block;
      font-size: 10px;
      font-weight: 700;
      letter-spacing: 0.6px;
      text-transform: uppercase;
      padding: 2px 7px;
      border-radius: 4px;

      &.upload { background: rgba(99,102,241,0.12); color: #6366f1; }
      &.onchain { background: var(--rw-approved-bg); color: var(--rw-approved-fg); }
    }
  `],
  template: `
    <div class="back-row">
      <button type="button" mat-button (click)="goBack()">
        <mat-icon>arrow_back</mat-icon>
        Back to Assets
      </button>
    </div>
    <h1 class="sr-only">Asset details</h1>

    @if (loading) {
      <div class="spinner-wrap"><mat-spinner diameter="40" /></div>
    } @else if (loadError) {
      <div class="request-error" role="alert">
        <mat-icon>cloud_off</mat-icon>
        <span>The asset could not be loaded.</span>
        <button mat-stroked-button type="button" (click)="loadAsset()">Retry</button>
      </div>
    } @else if (asset) {
      <div class="asset-header">
        <div class="asset-title">
          <h2>{{ asset.name }}</h2>
          <span class="asset-number">{{ asset.assetNumber }}</span>
          &nbsp;
          <app-status-badge [status]="asset.status" />
          @if (asset.jurisdiction) {
            <span class="jurisdiction-badge">{{ jurisdictionLabel(asset.jurisdiction) }}</span>
          }
        </div>
        <div class="asset-actions">
          @if (canMutate) {
          @if (asset.status === 'PENDING_APPROVAL') {
            <button type="button" mat-raised-button color="primary" (click)="approve()">Approve</button>
          }
          @if (asset.status === 'APPROVED') {
            <button type="button" mat-raised-button color="primary" (click)="issue()">Issue</button>
          }
          @if (asset.status === 'ISSUED') {
            <button type="button" mat-stroked-button color="warn" (click)="suspend()">Suspend</button>
          }
          @if (asset.status === 'SUSPENDED') {
            <button type="button" mat-stroked-button color="primary" (click)="reactivate()">Reactivate</button>
          }
          @if (asset.status === 'ISSUED' || asset.status === 'SUSPENDED') {
            <button type="button" mat-stroked-button color="warn" (click)="redeem()">Redeem</button>
          }
          @if (asset.status === 'REDEMPTION_PENDING') {
            <button type="button" mat-stroked-button color="warn" (click)="redeem()"
                    matTooltip="The burns are not all final yet. Resuming re-dispatches burns that failed; burns already submitted or confirmed are never repeated.">Resume redemption</button>
          }
          <button type="button" mat-stroked-button (click)="edit()">
            <mat-icon>edit</mat-icon>
            Edit
          </button>
          }
        </div>
      </div>

      @if (asset.status === 'TRANSFER_PENDING') {
        <div class="freeze-banner" role="status">
          Register frozen for a §§21/22 handover (TRANSFER_PENDING): trading, mint/burn/forced operations,
          corporate actions and register edits are refused until the transfer is completed or cancelled.
        </div>
      } @else if (asset.status === 'TRANSFERRED_OUT') {
        <div class="freeze-banner" role="status">
          The register of this asset was transferred to a successor registrar (TRANSFERRED_OUT). It is no longer administered here.
        </div>
      }

      <app-holder-sync-banner [asset]="asset" [canMutate]="canMutate" (changed)="loadAsset()" />

      <mat-tab-group animationDuration="200ms">
        <!-- Overview -->
        <mat-tab label="Overview">
          <div class="tab-content">
            <div class="field-grid">
              <div class="field-item">
                <div class="field-label">Asset ID</div>
                <div class="field-value"><code>{{ asset.id }}</code></div>
              </div>
              <div class="field-item">
                <div class="field-label">Issuer ID</div>
                <div class="field-value"><code>{{ asset.issuerId }}</code></div>
              </div>
              <div class="field-item">
                <div class="field-label">ISIN</div>
                <div class="field-value">{{ asset.isin ?? '—' }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">Token Standard</div>
                <div class="field-value">{{ asset.tokenStandard }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">On-chain Level</div>
                <div class="field-value">{{ asset.onchainLevel }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">Currency</div>
                <div class="field-value">{{ asset.currency ?? '—' }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">Issue Size{{ asset.currency ? ' (' + asset.currency + ')' : '' }}</div>
                <div class="field-value">
                  {{ asset.issueSize != null ? (asset.issueSize | number) : '—' }}
                  @if (issueSizeUnits !== null) { <span class="unit-note"> · {{ issueSizeUnits | number }} units</span> }
                </div>
              </div>
              <div class="field-item">
                <div class="field-label">Denomination (value of one unit)</div>
                <div class="field-value">{{ asset.denomination != null ? (asset.denomination | number) : '—' }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">Issue Date</div>
                <div class="field-value">{{ asset.issueDate ? (asset.issueDate | date:'mediumDate') : '—' }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">Maturity Date</div>
                <div class="field-value">{{ asset.maturityDate ? (asset.maturityDate | date:'mediumDate') : '—' }}</div>
              </div>
              <div class="field-item">
                <div class="field-label">Created At</div>
                <div class="field-value">{{ asset.createdAt | date:'medium' }}</div>
              </div>
            </div>
          </div>

          @if (asset.status === 'PENDING_APPROVAL' && asset.jurisdiction) {
            <div style="margin-top:20px">
              <div style="font-size:13px;font-weight:600;margin-bottom:10px;display:flex;align-items:center;gap:8px">
                <mat-icon style="font-size:16px">policy</mat-icon>
                KYC Compliance — {{ jurisdictionLabel(asset.jurisdiction) }}
                @if (kycCompliance?.fullyCompliant) {
                  <span style="font-size:11px;padding:2px 7px;border-radius:4px;background:var(--rw-approved-bg);color:var(--rw-approved-fg)">COMPLIANT</span>
                } @else if (kycCompliance) {
                  <span style="font-size:11px;padding:2px 7px;border-radius:4px;background:var(--rw-pending-bg);color:var(--rw-pending-fg)">INCOMPLETE</span>
                }
              </div>
              @if (kycComplianceLoading) {
                <div class="spinner-wrap"><mat-spinner diameter="24" /></div>
              } @else if (kycCompliance) {
                <div style="border:1px solid var(--rw-border);border-radius:6px;overflow:hidden;padding:4px 12px">
                  @for (doc of kycCompliance.documents; track doc.documentType) {
                    <div class="compliance-row">
                      @if (!doc.mandatory) {
                        <mat-icon class="comp-icon" style="color:var(--rw-text-muted)">radio_button_unchecked</mat-icon>
                      } @else if (doc.present && !doc.expired && !doc.tooOld) {
                        <mat-icon class="comp-icon" style="color:var(--rw-text-success)">check_circle</mat-icon>
                      } @else if (doc.tooOld) {
                        <mat-icon class="comp-icon" style="color:var(--rw-text-warning)">schedule</mat-icon>
                      } @else {
                        <mat-icon class="comp-icon" style="color:var(--rw-text-danger)">cancel</mat-icon>
                      }
                      <span class="comp-name">{{ doc.localName }}</span>
                      <span class="comp-note">
                        @if (doc.tooOld) { Document too old (max 90 days) }
                        @else if (doc.expired) { Expired }
                        @else if (!doc.present && doc.mandatory) { Missing }
                        @else if (!doc.mandatory) { Recommended }
                      </span>
                    </div>
                  }
                </div>
                @if (!kycCompliance.fullyCompliant) {
                  <p style="font-size:12px;color:var(--rw-text-muted);margin-top:8px">
                    <mat-icon style="font-size:14px;vertical-align:middle">info</mat-icon>
                    Approving with an incomplete KYC checklist will be recorded in the audit trail.
                  </p>
                }
              }
            </div>
          }
        </mat-tab>

        <!-- Deployments -->
        <mat-tab label="Deployments">
          <div class="tab-content">
            @if (deploymentsLoading) {
              <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
            } @else {
              @if (deploymentWizard; as wizard) {
                <div style="display:flex;justify-content:flex-end;margin-bottom:8px">
                  <a mat-stroked-button [routerLink]="['/assets', id, 'wizards', wizard.path]">
                    <mat-icon>rocket_launch</mat-icon>
                    {{ wizard.label }}
                  </a>
                </div>
              }
              <table mat-table [dataSource]="deployments">
                <ng-container matColumnDef="chain">
                  <th mat-header-cell *matHeaderCellDef>Chain</th>
                  <td mat-cell *matCellDef="let d">{{ d.chain | chainName }}</td>
                </ng-container>
                <ng-container matColumnDef="network">
                  <th mat-header-cell *matHeaderCellDef>Network</th>
                  <td mat-cell *matCellDef="let d">{{ d.network | chainName }}</td>
                </ng-container>
                <ng-container matColumnDef="contractAddress">
                  <th mat-header-cell *matHeaderCellDef>Contract Address</th>
                  <td mat-cell *matCellDef="let d">
                    @if (d.contractAddress) {
                      <app-address [address]="d.contractAddress" />
                    } @else { — }
                  </td>
                </ng-container>
                <ng-container matColumnDef="deploymentStatus">
                  <th mat-header-cell *matHeaderCellDef>Status</th>
                  <td mat-cell *matCellDef="let d">
                    <app-status-badge [status]="d.deploymentStatus" />
                  </td>
                </ng-container>
                <ng-container matColumnDef="deployedAt">
                  <th mat-header-cell *matHeaderCellDef>Deployed At</th>
                  <td mat-cell *matCellDef="let d">{{ d.deployedAt ? (d.deployedAt | date:'medium') : '—' }}</td>
                </ng-container>
                <tr mat-header-row *matHeaderRowDef="deploymentColumns"></tr>
                <tr mat-row *matRowDef="let row; columns: deploymentColumns;"></tr>
              </table>
              @if (deployments.length === 0) {
                <p class="text-muted" style="text-align:center;padding:24px">No deployments yet.</p>
              }
            }
          </div>
        </mat-tab>

        <!-- Holders -->
        <mat-tab label="Holders">
          <div class="tab-content">
            <div style="display:flex;justify-content:flex-end;margin-bottom:8px">
              <button type="button" mat-stroked-button (click)="exportHolderRegister()">
                <mat-icon>download</mat-icon>
                Export Register (CSV)
              </button>
            </div>
            @if (holdersLoading) {
              <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
            } @else {
              @if (holdersTruncated) {
                <p role="status" style="font-size:13px;color:var(--rw-text-warning)">Showing {{ holders.length }} of {{ holdersTotal }} holders; shares are not computed.</p>
              }
              <table mat-table [dataSource]="holders">
                <ng-container matColumnDef="address">
                  <th mat-header-cell *matHeaderCellDef>Address</th>
                  <td mat-cell *matCellDef="let h">
                    @if (h.address) { <app-address [address]="h.address" /> } @else { <span class="text-muted">— (no wallet)</span> }
                  </td>
                </ng-container>
                <ng-container matColumnDef="balance">
                  <th mat-header-cell *matHeaderCellDef>Balance</th>
                  <td mat-cell *matCellDef="let h">{{ h.balance | number }}</td>
                </ng-container>
                <ng-container matColumnDef="percentage">
                  <th mat-header-cell *matHeaderCellDef>% of Supply</th>
                  <td mat-cell *matCellDef="let h">{{ holdersTruncated ? '-' : (h.percentage | number:'1.2-2') + '%' }}</td>
                </ng-container>
                <ng-container matColumnDef="statement">
                  <th mat-header-cell *matHeaderCellDef></th>
                  <td mat-cell *matCellDef="let h">
                    @if (canIssueStatements && h.id && h.entryType === 'INDIVIDUAL') {
                      <button type="button" mat-button [disabled]="issuingStatementFor === h.id"
                              (click)="issueStatement(h)">Issue statement</button>
                    }
                  </td>
                </ng-container>
                <tr mat-header-row *matHeaderRowDef="holderColumns"></tr>
                <tr mat-row *matRowDef="let row; columns: holderColumns;"></tr>
              </table>
              @if (holders.length === 0) {
                <p class="text-muted" style="text-align:center;padding:24px">No holder data available.</p>
              }
            }
            <app-register-entries [assetId]="id" [canMutate]="canMutate" />
          </div>
        </mat-tab>

        <!-- Transfer History — indexed on-chain transfers (token_transfer), across all
             deployments; distinct from the ERC-3643-only "Transactions" tab below, which shows
             the registry's own submitted transactions (blockchain_transaction). -->
        <mat-tab label="Transfer History">
          <div class="tab-content">
            <rw-data-table
              [columns]="transferColumns"
              [rows]="transfers"
              [state]="transfersState"
              (retry)="loadTransferHistory()"
              [showFilter]="false"
              emptyMessage="No indexed on-chain transfers for this asset yet."
              paginationMode="server"
              [totalItems]="transfersTotalElements"
              [pageIndex]="transfersPageIndex"
              [pageSize]="transfersPageSize"
              (page)="onTransfersPage($event)">
            </rw-data-table>
          </div>
        </mat-tab>

        <!-- Term Sheet -->
        <mat-tab label="Term Sheet">
          <div class="tab-content">
            <div class="termsheet-header">
              <h3>Term Sheet Documents</h3>
              @if (canMutate) {
              <label>
                <input #tsFileInput type="file"
                  accept=".pdf,.html,.htm,.txt,.md,.json,.xml,.docx"
                  style="display:none"
                  (change)="onTermSheetFileSelected($event)" />
                <button type="button" mat-stroked-button (click)="tsFileInput.click()" [disabled]="tsUploading">
                  <mat-icon>upload_file</mat-icon>
                  @if (tsUploading) { Uploading… } @else { Upload }
                </button>
              </label>
              @if (deployments.length > 0 && deployments[0].deploymentStatus === 'CONFIRMED') {
                <button type="button" mat-stroked-button (click)="syncTermSheetFromChain()" [disabled]="tsSyncing">
                  <mat-icon>cloud_download</mat-icon>
                  @if (tsSyncing) { Syncing… } @else { Sync from Chain }
                </button>
              }
              }
            </div>

            @if (!asset.hasTermSheet && termSheetDocs.length === 0) {
              <div class="termsheet-warning">
                <mat-icon>warning_amber</mat-icon>
                No term sheet uploaded. eWpG requires a term sheet before this security can be approved.
              </div>
            }

            @if (tsLoading) {
              <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
            } @else if (termSheetDocs.length === 0) {
              <p class="text-muted" style="text-align:center;padding:24px">
                No documents attached. Upload a PDF or sync from a deployed contract.
              </p>
            } @else {
              <table mat-table [dataSource]="termSheetDocs" style="width:100%">
                <ng-container matColumnDef="type">
                  <th mat-header-cell *matHeaderCellDef>Type</th>
                  <td mat-cell *matCellDef="let d">{{ d.documentType }}</td>
                </ng-container>
                <ng-container matColumnDef="source">
                  <th mat-header-cell *matHeaderCellDef>Source</th>
                  <td mat-cell *matCellDef="let d">
                    <span class="source-badge" [class.onchain]="d.source !== 'UPLOAD'" [class.upload]="d.source === 'UPLOAD'">
                      {{ d.source === 'UPLOAD' ? 'Uploaded' : 'On-chain' }}
                    </span>
                  </td>
                </ng-container>
                <ng-container matColumnDef="fileName">
                  <th mat-header-cell *matHeaderCellDef>File</th>
                  <td mat-cell *matCellDef="let d">{{ d.fileName ?? '—' }}</td>
                </ng-container>
                <ng-container matColumnDef="mimeType">
                  <th mat-header-cell *matHeaderCellDef>Format</th>
                  <td mat-cell *matCellDef="let d">{{ d.mimeType }}</td>
                </ng-container>
                <ng-container matColumnDef="sizeBytes">
                  <th mat-header-cell *matHeaderCellDef>Size</th>
                  <td mat-cell *matCellDef="let d">{{ d.sizeBytes ? (d.sizeBytes / 1024 | number:'1.0-0') + ' KB' : '—' }}</td>
                </ng-container>
                <ng-container matColumnDef="uploadedAt">
                  <th mat-header-cell *matHeaderCellDef>Date</th>
                  <td mat-cell *matCellDef="let d">{{ d.uploadedAt | date:'shortDate' }}</td>
                </ng-container>
                <ng-container matColumnDef="actions">
                  <th mat-header-cell *matHeaderCellDef></th>
                  <td mat-cell *matCellDef="let d">
                    @if (d.contentAvailable) {
                      <button type="button" mat-icon-button matTooltip="Download" (click)="downloadTermSheet(d)">
                        <mat-icon>download</mat-icon>
                      </button>
                    }
                    @if (canMutate) {
                      <button type="button" mat-icon-button matTooltip="Delete" color="warn" (click)="deleteTermSheet(d)">
                        <mat-icon>delete_outline</mat-icon>
                      </button>
                    }
                  </td>
                </ng-container>
                <tr mat-header-row *matHeaderRowDef="termSheetColumns"></tr>
                <tr mat-row *matRowDef="let row; columns: termSheetColumns;"></tr>
              </table>
            }
          </div>
        </mat-tab>

        @if (canMutate) {
        <!-- Corporate Actions — coupon/dividend/split/redemption/call lifecycle -->
        <mat-tab label="Corporate Actions">
          <app-coupon-schedule [assetId]="id" />
          <app-corporate-actions [assetId]="id" />
        </mat-tab>

        <!-- Subscription Orders — primary-market submit/allocate/confirm/reject flow -->
        <mat-tab label="Subscription Orders">
          <app-subscription-orders [assetId]="id" />
        </mat-tab>

        <!-- Investor Limits — per-investor min-investment/max-holding/lockup overrides -->
        <mat-tab label="Investor Limits">
          <app-investor-limits [assetId]="id" />
        </mat-tab>

        <!-- Register Inspections — §10 eWpG requests to disclose this asset's register -->
        <mat-tab label="Register Inspections">
          <app-register-inspections [assetId]="id" />
        </mat-tab>

        <!-- Register Transfer — §§21/22 eWpG handover to a successor registry operator -->
        <mat-tab label="Register Transfer">
          <app-register-transfer [assetId]="id" />
        </mat-tab>

        <!-- Token Admin Grants — delegatable forcedTransfer/forcedApprove/forceBurn -->
        <mat-tab label="Token Admin Grants">
          <app-force-grants [assetId]="id" />
        </mat-tab>
        }

        <!-- Mint Control (only if CONTROL level) -->
        <!-- SPL_2022_CONFIDENTIAL gets no tab: the registry issues no units on it. -->
        @if (canMutate && asset.onchainLevel === 'CONTROL' && asset.tokenStandard !== 'SPL_2022_CONFIDENTIAL') {
          <mat-tab label="Mint Control">
            <div class="tab-content">
              <h3 style="font-size:16px;font-weight:500;margin-bottom:16px">Mint Tokens</h3>
              <div class="mint-form">
                <!-- dynamic: the hint wraps to a second line, which a fixed subscript would draw over "Amount" -->
                <mat-form-field appearance="outline" subscriptSizing="dynamic">
                  <mat-label>Recipient (registered holder)</mat-label>
                  <mat-select [(ngModel)]="mintAddress">
                    @for (h of mintRecipients; track h.walletAddress) {
                      <mat-option [value]="h.walletAddress">{{ h.walletAddress }}</mat-option>
                    }
                  </mat-select>
                  <mat-hint>Only ACTIVE, KYC-approved, screened holders of this asset are accepted; onboard a new holder first.</mat-hint>
                </mat-form-field>
                <mat-form-field appearance="outline">
                  <mat-label>Amount</mat-label>
                  <input matInput type="text" inputmode="numeric" autocomplete="off" [(ngModel)]="mintAmount" placeholder="Base units, e.g. 1000" />
                </mat-form-field>
                <div>
                  <button type="button" mat-raised-button color="primary" (click)="mintTokens()" [disabled]="!primaryDeploymentId || !mintAddress || !isWholeAmount(mintAmount)">
                    <mat-icon>add_circle</mat-icon>
                    Mint
                  </button>
                </div>
              </div>

              @if (isSolanaSplStandard) {
                <p style="margin:8px 0 0;color:var(--rw-text-secondary)">
                  The units go to the holder's associated token account, which is created if needed. A frozen account
                  must be thawed first. Cancelling units is a registry correction on the Solana Admin tab.
                </p>
              } @else {
              <mat-divider />

              <h3 style="font-size:16px;font-weight:500;margin:16px 0">Burn Tokens</h3>
              <div class="mint-form">
                <mat-form-field appearance="outline">
                  <mat-label>From Address</mat-label>
                  <input matInput [(ngModel)]="burnAddress" placeholder="0x..." />
                  <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                          (click)="pickAddress('WALLET', 'Select holder wallet', a => burnAddress = a)">
                    <mat-icon style="font-size:18px">contacts</mat-icon>
                  </button>
                </mat-form-field>
                <mat-form-field appearance="outline">
                  <mat-label>Amount</mat-label>
                  <input matInput type="text" inputmode="numeric" autocomplete="off" [(ngModel)]="burnAmount" placeholder="Base units, e.g. 1000" />
                </mat-form-field>
                <div>
                  <button type="button" mat-raised-button color="warn" (click)="burnTokens()" [disabled]="!primaryDeploymentId || !burnAddress || !isWholeAmount(burnAmount)">
                    <mat-icon>remove_circle</mat-icon>
                    Burn
                  </button>
                </div>
              </div>

              @if (canWhitelistHolders) {
                <mat-divider />

                <h3 style="font-size:16px;font-weight:500;margin:16px 0">Holder whitelist</h3>
                <p style="margin:0 0 12px;color:var(--rw-text-secondary)">
                  A wallet receives or moves tokens only once it is whitelisted. Settling a subscription whitelists the
                  wallet itself; use this for corrections. Both directions need step-up and a second approver, and a
                  wallet is added only for an active, KYC-approved, screened holder of this asset.
                </p>
                <div class="mint-form">
                  <mat-form-field appearance="outline">
                    <mat-label>Wallet (registered holder)</mat-label>
                    <mat-select [(ngModel)]="whitelistAddress">
                      @for (h of mintRecipients; track h.walletAddress) {
                        <mat-option [value]="h.walletAddress">{{ h.walletAddress }}</mat-option>
                      }
                    </mat-select>
                  </mat-form-field>
                  <div style="display:flex;gap:8px">
                    <button type="button" mat-raised-button color="primary" (click)="setWhitelisted(true)"
                            [disabled]="!primaryDeploymentId || !whitelistAddress">
                      <mat-icon>how_to_reg</mat-icon>
                      Whitelist
                    </button>
                    <button type="button" mat-stroked-button color="warn" (click)="setWhitelisted(false)"
                            [disabled]="!primaryDeploymentId || !whitelistAddress">
                      <mat-icon>person_off</mat-icon>
                      Remove
                    </button>
                  </div>
                </div>
              }

              <mat-divider />

              <!-- Mint Control Rules -->
              <div style="display:flex;justify-content:space-between;align-items:center;margin:16px 0 12px">
                <h3 style="font-size:16px;font-weight:500;margin:0">Allowance &amp; Auto-Approval Rules</h3>
                <button type="button" mat-stroked-button (click)="openAddRuleDialog()">
                  <mat-icon>add</mat-icon> Add Rule
                </button>
              </div>
              @if (rulesLoading) {
                <div class="spinner-wrap"><mat-spinner diameter="28" /></div>
              } @else {
                <table mat-table [dataSource]="mintRules">
                  <ng-container matColumnDef="target">
                    <th mat-header-cell *matHeaderCellDef>Target Address</th>
                    <td mat-cell *matCellDef="let r"><app-address [address]="r.targetAddress" /></td>
                  </ng-container>
                  <ng-container matColumnDef="type">
                    <th mat-header-cell *matHeaderCellDef>Type</th>
                    <td mat-cell *matCellDef="let r">{{ r.ruleType }}</td>
                  </ng-container>
                  <ng-container matColumnDef="maxAmount">
                    <th mat-header-cell *matHeaderCellDef>Max Amount</th>
                    <td mat-cell *matCellDef="let r">{{ r.maxAmount ?? '—' }}</td>
                  </ng-container>
                  <ng-container matColumnDef="created">
                    <th mat-header-cell *matHeaderCellDef>Created</th>
                    <td mat-cell *matCellDef="let r">{{ r.createdAt | date:'mediumDate' }}</td>
                  </ng-container>
                  <ng-container matColumnDef="actions">
                    <th mat-header-cell *matHeaderCellDef></th>
                    <td mat-cell *matCellDef="let r">
                      <button type="button" mat-icon-button color="warn" [matTooltip]="'Deactivate rule'" (click)="deleteRule(r)">
                        <mat-icon>delete</mat-icon>
                      </button>
                    </td>
                  </ng-container>
                  <tr mat-header-row *matHeaderRowDef="ruleColumns"></tr>
                  <tr mat-row *matRowDef="let row; columns: ruleColumns;"></tr>
                </table>
                @if (mintRules.length === 0) {
                  <p style="text-align:center;padding:16px;color:var(--rw-text-secondary)">No mint control rules defined.</p>
                }
              }
              }
            </div>
          </mat-tab>
        }

        <!-- Gas Sponsorship (any deployed asset — backs the on-chain EwpgPaymaster) -->
        @if (deployments.length > 0) {
          <mat-tab label="Gas Sponsorship">
            <div class="tab-content">
              <p style="font-size:13px;color:var(--rw-text-secondary);margin:0 0 16px;max-width:640px">
                Sponsor gas fees for this deployment's investors so they can transact without
                holding native gas tokens, via the <code>EwpgPaymaster</code> ERC-4337 paymaster.
                Set a deployment-specific override here, or leave it unset to inherit the
                issuer's default (configured on the issuer's Customers page). If neither is
                configured, investors pay their own gas.
              </p>

              @if (gasSponsorshipLoading) {
                <div class="spinner-wrap"><mat-spinner diameter="28" /></div>
              } @else {
                <div style="display:flex;align-items:center;gap:10px;margin-bottom:20px;padding:12px 16px;border:1px solid var(--rw-border);border-radius:var(--rw-radius);background:var(--rw-surface)">
                  <mat-icon [style.color]="effectiveGasPolicy ? 'var(--rw-approved-fg)' : 'var(--rw-text-muted)'">
                    {{ effectiveGasPolicy ? 'local_gas_station' : 'money_off' }}
                  </mat-icon>
                  @if (effectiveGasPolicy) {
                    <span style="font-size:13px">
                      Currently sponsored by <strong>{{ effectiveGasPolicy.sponsor === 'ISSUER' ? 'the issuer' : 'the operator' }}</strong>,
                      up to {{ effectiveGasPolicy.monthlyCapEth ?? 'an unlimited' }} ETH/month
                      — {{ effectiveGasPolicy.assetDeploymentId ? 'a deployment-specific override' : "inherited from the issuer's default" }}.
                    </span>
                  } @else {
                    <span style="font-size:13px;color:var(--rw-text-secondary)">No gas sponsorship configured — investors pay their own gas.</span>
                  }
                </div>

                @if (effectiveGasPolicy && gasOnchainUnavailable) {
                  <div role="status" style="margin-bottom:20px;font-size:13px;color:var(--rw-text-secondary)">On-chain paymaster status is unavailable (could not be loaded).</div>
                }
                @if (effectiveGasPolicy && gasOnchain) {
                  <div style="margin-bottom:20px;padding:12px 16px;border:1px solid var(--rw-border);border-radius:var(--rw-radius);background:var(--rw-surface);font-size:13px">
                    <div style="font-weight:500;margin-bottom:8px">On-chain (EwpgPaymaster)</div>
                    @if (gasOnchain.status === 'NO_POLICY') {
                      <span style="color:var(--rw-text-secondary)">No sponsorship policy applies to this deployment.</span>
                    } @else if (gasOnchain.status === 'NO_CHAIN') {
                      <span style="color:var(--rw-text-secondary)">This deployment is not on an EVM chain yet — nothing to read on chain.</span>
                    } @else if (gasOnchain.status === 'NOT_CONFIGURED' || !gasOnchain.configured) {
                      <span style="color:var(--rw-pending-fg)">Not configured: no paymaster address is set for {{ gasOnchain.chainIdentifier }}, so no vouchers are issued and investors pay their own gas.</span>
                    } @else if (gasOnchain.error) {
                      <span style="color:var(--rw-rejected-fg)">Could not read the paymaster: {{ gasOnchain.error }}</span>
                    } @else if (!gasOnchain.registered) {
                      <span style="color:var(--rw-pending-fg)">Policy not registered on chain yet. The funder must call
                        <code>registerPolicy</code> with id <code style="word-break:break-all">{{ gasOnchain.policyId }}</code>
                        from a wallet whose organisation holds the <code>paymaster.register-policy</code> permission
                        (grant it to the funder's organisation first; <code>paymaster.configure</code> is for the operator
                        organisation only).</span>
                    } @else {
                      <div style="display:grid;grid-template-columns:max-content 1fr;gap:4px 16px">
                        <span style="color:var(--rw-text-secondary)">Status</span>
                        <span [style.color]="gasOnchain.active ? 'var(--rw-approved-fg)' : 'var(--rw-rejected-fg)'">{{ gasOnchain.active ? 'Active' : 'Inactive' }}</span>
                        <span style="color:var(--rw-text-secondary)">Available</span>
                        <span>{{ formatWei(gasOnchain.balanceWei) }} ETH</span>
                        <span style="color:var(--rw-text-secondary)">Reserved (in-flight)</span>
                        <span>{{ formatWei(gasOnchain.reservedWei) }} ETH</span>
                        <span style="color:var(--rw-text-secondary)">Per-org cap</span>
                        <span>{{ formatWei(gasOnchain.orgBudgetCapWei) }} ETH</span>
                        <span style="color:var(--rw-text-secondary)">Funder</span>
                        <code style="word-break:break-all">{{ gasOnchain.funder }}</code>
                        <span style="color:var(--rw-text-secondary)">Voucher signer</span>
                        <code style="word-break:break-all">{{ gasOnchain.signer }}</code>
                      </div>
                      @if (gasOnchain.active && !effectiveGasPolicy.active) {
                        <p style="margin:8px 0 0;color:var(--rw-pending-fg)">Deactivated here, still active on chain — the funder or an operator-organisation wallet holding <code>paymaster.configure</code> should call <code>setPolicyActive(policyId, false)</code>.</p>
                      }
                    }
                  </div>
                }

                @if (canMutate) {
                <h3 style="font-size:14px;font-weight:500;margin:0 0 12px">Set a deployment-specific override</h3>
                <div class="mint-form">
                  <mat-form-field appearance="outline">
                    <mat-label>Sponsor</mat-label>
                    <mat-select [(ngModel)]="gasSponsor">
                      <mat-option value="ISSUER">Issuer</mat-option>
                      <mat-option value="OPERATOR">Operator</mat-option>
                    </mat-select>
                  </mat-form-field>
                  <mat-form-field appearance="outline">
                    <mat-label>Monthly cap (ETH)</mat-label>
                    <input matInput type="number" min="0" step="0.01" [(ngModel)]="gasMonthlyCapEth" />
                  </mat-form-field>
                  <div style="display:flex;gap:8px">
                    <button type="button" mat-raised-button color="primary" (click)="saveGasSponsorshipOverride()">
                      <mat-icon>save</mat-icon>
                      Save override
                    </button>
                    @if (effectiveGasPolicy?.assetDeploymentId) {
                      <button type="button" mat-stroked-button color="warn" (click)="deactivateGasSponsorshipOverride()">
                        <mat-icon>remove_circle_outline</mat-icon>
                        Remove override
                      </button>
                    }
                  </div>
                </div>
                }
              }
            </div>
          </mat-tab>
        }

        <!-- Vault (ERC-4626 / ERC-7540 tokenized funds — NAV strikes + redemption requests) -->
        @if (canMutate && isVaultStandard && primaryDeploymentId) {
          <mat-tab label="Vault">
            <div class="tab-content">
              <app-nav-strike [deploymentId]="primaryDeploymentId" />
              <mat-divider style="margin:20px 0" />
              @if (vaultNavUnavailable) {
                <p role="status" style="font-size:13px;color:var(--rw-text-secondary)">Latest NAV strike unavailable (could not be loaded).</p>
              }
              <app-vault-requests [deploymentId]="primaryDeploymentId" [latestNav]="latestVaultNav" />
            </div>
          </mat-tab>
        }

        <!-- Solana Admin (SPL Token-2022 — Permanent Delegate forced-transfer/force-burn, freeze/thaw) -->
        @if (canMutate && isSolanaSplStandard && primaryDeploymentId) {
          <mat-tab label="Solana Admin">
            <app-solana-admin [assetId]="id" [deploymentId]="primaryDeploymentId" [tokenStandard]="asset!.tokenStandard" />
          </mat-tab>
        }

        <!-- Slots (ERC-3525 semi-fungible bonds — tranche admin, regulatory token ops) -->
        @if (canMutate && isErc3525 && primaryDeploymentId) {
          <mat-tab label="Slots">
            <div class="tab-content">
              <app-slot-admin [deploymentId]="primaryDeploymentId" />
            </div>
          </mat-tab>
        }

        @if (isConfidential && primaryDeploymentId) {
          <mat-tab label="Confidential Balances">
            <div class="tab-content">
              <app-confidential-viewer-panel [assetId]="id" [deploymentId]="primaryDeploymentId" />
            </div>
          </mat-tab>
        }

        <!-- ── ERC-3643 Mode: T-REX tabs (shown when tokenStandard is ERC3643 or CONF_ERC3643) ── -->
        @if (isErc3643) {
          <!-- T-REX Suite / Identity Registry: the full T-REX six-contract suite
               (Erc3643Suite/Erc3643LifecycleService) is a plaintext-only concept — confidential
               deployments (via EwpgConfidentialFactory) never get an Erc3643Suite row and instead
               point at a single shared identityRegistry/compliance pair set at deploy time, so
               these tabs genuinely don't apply and are hidden rather than shown broken. -->
          @if (!isConfidential) {
          <!-- T-REX Suite -->
          <mat-tab label="T-REX Suite">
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
          </mat-tab>

          <!-- Identity Registry -->
          <mat-tab label="Identity Registry">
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
          </mat-tab>
          }

          <!-- Compliance / Regulatory Actions. The compliance-status panel (investor limits,
               active T-REX modules) is plaintext-suite-specific; the admin-actions panel below it
               applies to both — its buttons are routed to the plaintext or confidential-specific
               backend endpoints in the component (see isConfidential branches in pauseToken() etc). -->
          <mat-tab label="Compliance">
            <div class="tab-content">
              @if (isConfidential) {
                <p style="color:var(--rw-text-secondary);font-size:13px;margin-bottom:16px">
                  Confidential ERC-3643 tokens share a single IdentityRegistry/Compliance pair
                  configured at deploy time — there is no per-suite compliance-module panel.
                  Use the Regulatory Actions below.
                </p>
              } @else if (complianceLoading) {
                <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
              } @else if (complianceStatus) {
                <div class="field-grid" style="margin-bottom:24px">
                  <div class="field-item">
                    <div class="field-label">Investors</div>
                    <div class="field-value">
                      {{ complianceStatus.investorCount }}
                      @if (complianceStatus.maxInvestors) { / {{ complianceStatus.maxInvestors }} max }
                      @else { (no limit) }
                    </div>
                  </div>
                  <div class="field-item">
                    <div class="field-label">Max Balance Per Investor</div>
                    <div class="field-value">{{ complianceStatus.maxBalance || 'No limit' }}</div>
                  </div>
                  <div class="field-item">
                    <div class="field-label">Transfer Cooldown</div>
                    <div class="field-value">{{ complianceStatus.transferCooldown ? (complianceStatus.transferCooldown + 's') : 'Disabled' }}</div>
                  </div>
                  <div class="field-item">
                    <div class="field-label">Blocked Countries</div>
                    <div class="field-value">
                      @if (complianceStatus.blockedCountries.length === 0) { None }
                      @else { {{ complianceStatus.blockedCountries.join(', ') }} }
                    </div>
                  </div>
                </div>
                <h4 style="font-size:14px;font-weight:500;margin-bottom:8px">Active Modules</h4>
                <table mat-table [dataSource]="complianceStatus.modules">
                  <ng-container matColumnDef="type"><th mat-header-cell *matHeaderCellDef>Type</th><td mat-cell *matCellDef="let m">{{ m.moduleType }}</td></ng-container>
                  <ng-container matColumnDef="address"><th mat-header-cell *matHeaderCellDef>Address</th><td mat-cell *matCellDef="let m"><app-address [address]="m.moduleAddress" /></td></ng-container>
                  <tr mat-header-row *matHeaderRowDef="['type','address']"></tr>
                  <tr mat-row *matRowDef="let row; columns: ['type','address'];"></tr>
                </table>
              }

              @if (canMutate) {
              <!-- Admin Actions -->
              <mat-divider style="margin:24px 0" />
              <h4 style="font-size:14px;font-weight:500;margin-bottom:12px">Regulatory Actions</h4>
              <div style="display:flex;flex-direction:column;gap:16px;max-width:480px">
                <!-- Pause / Unpause -->
                <div style="display:flex;gap:8px">
                  <button type="button" mat-stroked-button color="warn" (click)="pauseToken()">
                    <mat-icon>pause_circle</mat-icon> Pause All Transfers
                  </button>
                  <button type="button" mat-stroked-button color="primary" (click)="unpauseToken()">
                    <mat-icon>play_circle</mat-icon> Unpause Transfers
                  </button>
                </div>
                <!-- Freeze -->
                <div class="mint-form">
                  <div class="form-row">
                    <mat-form-field appearance="outline">
                      <mat-label>Address to Freeze/Unfreeze</mat-label>
                      <input matInput [(ngModel)]="freezeAddress" placeholder="0x..." />
                      <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                              (click)="pickAddress('WALLET', 'Select address to freeze', a => freezeAddress = a)">
                        <mat-icon style="font-size:18px">contacts</mat-icon>
                      </button>
                    </mat-form-field>
                    <button type="button" mat-stroked-button color="warn" [disabled]="!freezeAddress" (click)="freezeAddr()" style="height:56px">Freeze</button>
                    <button type="button" mat-stroked-button color="primary" [disabled]="!freezeAddress" (click)="unfreezeAddr()" style="height:56px">Unfreeze</button>
                  </div>
                </div>
                <!-- Forced Transfer -->
                <!-- No "Forced Approve" here: T-REX/ERC-3643 has no forcedApprove agent
                     operation (approvals are between owner/spender, not registry-forced). -->
                <div class="mint-form">
                  <p style="font-size:12px;color:var(--rw-text-muted);margin:0 0 4px">Forced Transfer (§ eWpG / MiCAR Art. 36)</p>
                  <mat-form-field appearance="outline">
                    <mat-label>From Address</mat-label>
                    <input matInput [(ngModel)]="forceFrom" placeholder="0x..." />
                    <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                            (click)="pickAddress('WALLET', 'Select source wallet', a => forceFrom = a)">
                      <mat-icon style="font-size:18px">contacts</mat-icon>
                    </button>
                  </mat-form-field>
                  <mat-form-field appearance="outline">
                    <mat-label>To (registered holder)</mat-label>
                    <mat-select [(ngModel)]="forceTo" data-testid="force-to">
                      @if (forceTo && !isRecipient(forceTo)) {
                        <mat-option [value]="forceTo">{{ forceTo }} (not in the register list)</mat-option>
                      }
                      @for (h of mintRecipients; track h.walletAddress) {
                        <mat-option [value]="h.walletAddress">{{ h.walletAddress }}</mat-option>
                      }
                    </mat-select>
                    <mat-hint>Only ACTIVE, KYC-approved, screened holders of this asset are accepted; onboard a new holder first.</mat-hint>
                  </mat-form-field>
                  <div class="form-row">
                    <mat-form-field appearance="outline">
                      <mat-label>Amount</mat-label>
                      <input matInput type="text" inputmode="numeric" autocomplete="off" [(ngModel)]="forceAmount" placeholder="Base units, e.g. 1000" />
                    </mat-form-field>
                    <mat-form-field appearance="outline">
                      <mat-label>Legal Basis / Reason</mat-label>
                      <input matInput [(ngModel)]="forceReason" placeholder="AWG §17 … (min. 10 characters)" />
                    </mat-form-field>
                  </div>
                  <div>
                    <button type="button" mat-raised-button color="warn"
                            [disabled]="!forceFrom || !forceTo || !forceAmount"
                            (click)="executeForceTransfer()">
                      <mat-icon>swap_horiz</mat-icon> Execute Forced Transfer
                    </button>
                  </div>
                </div>
                <!-- Force Burn -->
                <div class="mint-form">
                  <p style="font-size:12px;color:var(--rw-text-muted);margin:0 0 4px">Force Burn (eWpG §26 / MiCAR Art. 94)</p>
                  <div class="form-row">
                    <mat-form-field appearance="outline">
                      <mat-label>From Address</mat-label>
                      <input matInput [(ngModel)]="forceBurnFrom" placeholder="0x..." />
                      <button matSuffix mat-icon-button type="button" matTooltip="Pick from address book"
                              (click)="pickAddress('WALLET', 'Select holder wallet', a => forceBurnFrom = a)">
                        <mat-icon style="font-size:18px">contacts</mat-icon>
                      </button>
                    </mat-form-field>
                    <mat-form-field appearance="outline">
                      <mat-label>Amount</mat-label>
                      <input matInput type="text" inputmode="numeric" autocomplete="off" [(ngModel)]="forceBurnAmount" placeholder="Base units, e.g. 1000" />
                    </mat-form-field>
                  </div>
                  <mat-form-field appearance="outline">
                    <mat-label>Legal Basis</mat-label>
                    <input matInput [(ngModel)]="forceBurnLegalBasis" placeholder="eWpG §26 … (min. 10 characters)" />
                  </mat-form-field>
                  <div>
                    <button type="button" mat-raised-button color="warn"
                            [disabled]="!forceBurnFrom || !forceBurnAmount"
                            (click)="executeForceBurn()">
                      <mat-icon>local_fire_department</mat-icon> Force Burn
                    </button>
                  </div>
                </div>
              </div>
              }
            </div>
          </mat-tab>

          <!-- Bulk Operations — CSV batch-mint/batch-forced-transfer/batch-burn. Batch operations
               have no equivalent on ConfidentialERC3643.sol at all (only single-address
               confidentialMint/confidentialBurn exist), so this is plaintext-only. -->
          @if (!isConfidential && canMutate && primaryDeploymentId) {
            <mat-tab label="Bulk Operations">
              <app-bulk-erc3643-ops [assetId]="id" [deploymentId]="primaryDeploymentId" />
            </mat-tab>
          }

          @if (!isConfidential) {
          <!-- Trusted Issuers -->
          <mat-tab label="Trusted Issuers">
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
          </mat-tab>

          <!-- Claim Topics -->
          <mat-tab label="Claim Topics">
            <div class="tab-content">
              <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:16px">
                <strong>Required Claim Topics</strong>
                @if (canMutate) {
                <button type="button" mat-raised-button color="primary" (click)="openAddClaimTopicDialog()">
                  <mat-icon>add</mat-icon> Add Topic
                </button>
                }
              </div>
              @if (topicsLoading) {
                <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
              } @else {
                <table mat-table [dataSource]="claimTopics">
                  <ng-container matColumnDef="topic"><th mat-header-cell *matHeaderCellDef>Topic #</th><td mat-cell *matCellDef="let t">{{ t.topic }}</td></ng-container>
                  <ng-container matColumnDef="label"><th mat-header-cell *matHeaderCellDef>Label</th><td mat-cell *matCellDef="let t">{{ t.label }}</td></ng-container>
                  <tr mat-header-row *matHeaderRowDef="['topic','label']"></tr>
                  <tr mat-row *matRowDef="let row; columns: ['topic','label'];"></tr>
                </table>
                @if (claimTopics.length === 0) {
                  <p style="text-align:center;padding:24px;color:var(--rw-text-secondary)">No claim topics required.</p>
                }
              }
            </div>
          </mat-tab>
          }

          <!-- Transactions tab — always shown for ERC-3643 assets -->
          <mat-tab label="Transactions">
            <div class="tab-content">
              <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:16px">
                <strong>Blockchain Transactions</strong>
                <button type="button" mat-stroked-button (click)="loadTxHistory()">
                  <mat-icon>refresh</mat-icon> Refresh
                </button>
              </div>
              @if (txHistoryLoading) {
                <div class="spinner-wrap"><mat-spinner diameter="32" /></div>
              } @else if (txHistory.length === 0) {
                <p style="text-align:center;padding:24px;color:var(--rw-text-secondary)">No transactions yet.</p>
              } @else {
                <table mat-table [dataSource]="txHistory" class="full-width-table">
                  <ng-container matColumnDef="method">
                    <th mat-header-cell *matHeaderCellDef>Method</th>
                    <td mat-cell *matCellDef="let tx"><code style="font-size:11px">{{ tx.methodName }}</code></td>
                  </ng-container>
                  <ng-container matColumnDef="status">
                    <th mat-header-cell *matHeaderCellDef>Status</th>
                    <td mat-cell *matCellDef="let tx">
                      <span [style.color]="tx.status === 'SUCCESS' ? 'var(--rw-text-success)' : (tx.status === 'PENDING' || tx.status === 'TIMEOUT') ? 'var(--rw-text-warning)' : 'var(--rw-text-danger)'"
                            style="font-weight:600;font-size:12px"
                            [matTooltip]="tx.status === 'TIMEOUT' ? 'Not yet mined — may still execute. Not a failure.' : tx.status === 'REPLACED' ? 'Replaced on chain by another transaction at the same nonce.' : ''">
                        {{ tx.status === 'TIMEOUT' ? 'AWAITING CHAIN' : tx.status }}
                      </span>
                    </td>
                  </ng-container>
                  <!-- Verified outcome of confidential forced ops: a SUCCESS tx may have moved 0
                       (all-or-nothing FHE select), so the correction history shows what the
                       backend decrypted, not just that the tx did not revert. -->
                  <ng-container matColumnDef="outcome">
                    <th mat-header-cell *matHeaderCellDef>Outcome</th>
                    <td mat-cell *matCellDef="let tx">
                      @if (isConfidentialForcedOp(tx)) {
                        @switch (tx.executionOutcome) {
                          @case ('EXECUTED') {
                            <span class="outcome-badge" style="color:var(--rw-text-success)">Executed</span>
                          }
                          @case ('NOT_EXECUTED_INSUFFICIENT_BALANCE') {
                            <span class="outcome-badge" style="color:var(--rw-text-danger)"
                                  matTooltip="The holder's encrypted balance was below the ordered amount; the contract moved 0.">
                              Not executed — insufficient balance
                            </span>
                          }
                          @case ('UNVERIFIED_DECRYPT_FAILED') {
                            <span class="outcome-badge" style="color:var(--rw-text-warning)"
                                  matTooltip="The moved amount could not be decrypted; verify manually.">
                              Unverified — decrypt failed
                            </span>
                          }
                          @case ('UNVERIFIED_INCONSISTENT') {
                            <span class="outcome-badge" style="color:var(--rw-text-warning)"
                                  matTooltip="The receipt did not match the ordered correction; verify manually.">
                              Unverified — inconsistent
                            </span>
                          }
                          @default {
                            @if (tx.status === 'SUCCESS') {
                              <span class="outcome-badge" style="color:var(--rw-text-info)">Verifying…</span>
                            } @else { — }
                          }
                        }
                        @if (canMutate && tx.executionOutcome && tx.executionOutcome !== 'EXECUTED') {
                          <button type="button" mat-button color="primary" (click)="reissueForcedOp(tx)"
                                  matTooltip="Prefill the Compliance form with this correction so it can be re-issued with a corrected amount">
                            <mat-icon>replay</mat-icon> Re-issue
                          </button>
                        }
                      } @else { — }
                    </td>
                  </ng-container>
                  <ng-container matColumnDef="actor">
                    <th mat-header-cell *matHeaderCellDef>Actor</th>
                    <td mat-cell *matCellDef="let tx">{{ tx.actorName || '—' }}</td>
                  </ng-container>
                  <ng-container matColumnDef="created">
                    <th mat-header-cell *matHeaderCellDef>Submitted</th>
                    <td mat-cell *matCellDef="let tx">{{ tx.createdAt | date:'short' }}</td>
                  </ng-container>
                  <ng-container matColumnDef="block">
                    <th mat-header-cell *matHeaderCellDef>Block</th>
                    <td mat-cell *matCellDef="let tx">{{ tx.blockNumber ?? '—' }}</td>
                  </ng-container>
                  <tr mat-header-row *matHeaderRowDef="txColumns"></tr>
                  <tr mat-row *matRowDef="let row; columns: txColumns;"></tr>
                </table>
              }
            </div>
          </mat-tab>
        }
      </mat-tab-group>
    } @else {
      <p class="text-muted">Asset not found.</p>
    }
  `,
})
export class AssetDetailComponent implements OnInit {
  @Input() id!: string;

  private readonly assetService = inject(AssetService);
  private readonly erc3643Service = inject(Erc3643Service);
  private readonly confidentialService = inject(ConfidentialService);
  private readonly mintControlService = inject(MintControlService);
  private readonly gasSponsorshipService = inject(GasSponsorshipService);
  private readonly vaultService = inject(VaultService);
  private readonly txService = inject(TransactionService);
  private readonly router = inject(Router);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly slotService = inject(SlotService);
  private readonly auth = inject(AuthService);
  private readonly statementService = inject(RegisterStatementService);

  readonly canMutate = this.auth.hasRole('REGISTRY_ADMIN');
  readonly canIssueStatements = this.canMutate || this.auth.hasRole('COMPLIANCE_OFFICER');
  issuingStatementFor: string | null = null;

  loading = true;
  loadError = false;
  deploymentsLoading = false;
  holdersLoading = false;

  asset: Asset | null = null;

  /** The issue size is money; this is how many whole units it makes (null without a unit value). */
  get issueSizeUnits(): number | null {
    const a = this.asset;
    if (!a || a.issueSize == null || !a.denomination || a.denomination <= 0) return null;
    return Math.round((a.issueSize / a.denomination) * 1e6) / 1e6;
  }
  deployments: AssetDeployment[] = [];
  holders: AssetHolder[] = [];
  /** Page cap hit: the list is partial and percentages are not register shares. */
  holdersTruncated = false;
  holdersTotal = 0;

  readonly deploymentColumns = ['chain', 'network', 'contractAddress', 'deploymentStatus', 'deployedAt'];
  readonly holderColumns = ['address', 'balance', 'percentage', 'statement'];

  mintAddress = '';
  /** Decimal STRING (a JS number loses precision above 2^53 - P4B-7). */
  mintAmount: string | null = null;
  burnAddress = '';
  burnAmount: string | null = null;

  // ── KYC Compliance ────────────────────────────────────────────────────────
  kycCompliance: KycComplianceResponse | null = null;
  kycComplianceLoading = false;

  // ── Term Sheet ────────────────────────────────────────────────────────────
  tsLoading = false;
  tsUploading = false;
  tsSyncing = false;
  termSheetDocs: AssetDocument[] = [];
  readonly termSheetColumns = ['type', 'source', 'fileName', 'mimeType', 'sizeBytes', 'uploadedAt', 'actions'];

  // ── Mint Control Rules ────────────────────────────────────────────────────
  rulesLoading = false;
  mintRules: MintControlRule[] = [];
  newRuleAddress = '';
  newRuleType: RuleType = 'MINT_ALLOWANCE';
  newRuleMax = '';
  readonly ruleColumns = ['target', 'type', 'maxAmount', 'created', 'actions'];

  // ── Gas Sponsorship ───────────────────────────────────────────────────────
  gasSponsorshipLoading = false;
  effectiveGasPolicy: GasSponsorshipPolicy | null = null;
  gasSponsor: GasSponsor = 'ISSUER';
  gasMonthlyCapEth: number | null = 0.1;
  gasOnchain: GasSponsorshipOnchainStatus | null = null;
  gasOnchainUnavailable = false;

  // ── ERC-3643 state ────────────────────────────────────────────────────────
  get isErc3643(): boolean {
    return this.asset?.tokenStandard === 'ERC3643' || this.asset?.tokenStandard === 'CONF_ERC3643';
  }

  get isErc3525(): boolean {
    return this.asset?.tokenStandard === 'ERC3525';
  }

  get isConfidential(): boolean {
    return this.asset?.tokenStandard === 'CONF_ERC20' || this.asset?.tokenStandard === 'CONF_ERC3643';
  }

  /** The wizard that deploys this asset, while there is no deployment running or live. */
  get deploymentWizard(): { path: string; label: string } | null {
    if (!this.asset || !this.canMutate || this.deployments.some((d) => d.deploymentStatus !== 'FAILED')) return null;
    if (this.isVaultStandard) return { path: 'vault-setup', label: 'Deploy vault' };
    return BOND_STANDARD_CHAINS[this.asset.tokenStandard] ? { path: 'bond-issuance', label: 'Set bond terms and deploy' } : null;
  }

  get isVaultStandard(): boolean {
    return !!this.asset && VAULT_STANDARDS.includes(this.asset.tokenStandard);
  }

  get isSolanaSplStandard(): boolean {
    return !!this.asset && (
      this.asset.tokenStandard === 'SPL' || this.asset.tokenStandard === 'SPL_2022' ||
      this.asset.tokenStandard === 'SPL_2022_BOND' || this.asset.tokenStandard === 'SPL_2022_CONFIDENTIAL'
    );
  }

  get primaryDeploymentId(): string | null {
    return this.deployments[0]?.id ?? null;
  }

  // ── Vault (ERC-4626 / ERC-7540) state ────────────────────────────────────
  latestVaultNav: number | null = null;
  /** The NAV strikes could not be loaded (not merely absent). */
  vaultNavUnavailable = false;

  private loadLatestVaultNav(deploymentId: string): void {
    this.vaultService.getNavStrikes(deploymentId).subscribe({
      next: (strikes) => {
        this.latestVaultNav = strikes[0]?.navPerShare ?? null;
        this.vaultNavUnavailable = false;
        this.cdr.markForCheck();
      },
      error: (err) => {
        // 404 = no strike recorded yet: not an error. Anything else is surfaced instead of reading as "no NAV".
        this.latestVaultNav = null;
        this.vaultNavUnavailable = err?.status !== 404;
        this.cdr.markForCheck();
      },
    });
  }

  suiteLoading = false;
  irLoading = false;
  complianceLoading = false;
  issuersLoading = false;
  topicsLoading = false;

  suite: Erc3643Suite | null = null;
  identityRegistry: IdentityRegistryEntry[] = [];
  complianceStatus: ComplianceStatus | null = null;
  trustedIssuers: TrustedIssuer[] = [];
  claimTopics: ClaimTopic[] = [];

  readonly irColumns = ['wallet', 'entity', 'identity', 'country', 'verified', 'actions'];

  countryLabel(code: number): string {
    const c = countryByNumeric(code);
    return c ? `${c.name} (${code})` : String(code);
  }
  readonly issuerColumns = ['address', 'topics', 'added', 'actions'];

  // ── Admin / regulatory action fields ─────────────────────────────────────
  freezeAddress = '';
  forceFrom = '';
  forceTo = '';
  forceAmount = '';
  forceReason = '';
  forceBurnFrom = '';
  forceBurnAmount = '';
  forceBurnLegalBasis = '';

  ngOnInit(): void {
    this.loadAsset();
  }

  loadAsset(): void {
    this.loading = true;
    this.loadError = false;
    this.assetService.getAsset(this.id).subscribe({
      next: (asset) => {
        this.asset = asset;
        this.loading = false;
        this.loadError = false;
        this.cdr.markForCheck();
        this.loadDeployments();
        this.loadHolders();
        this.loadTermSheetDocs();
        this.loadTransferHistory();
        if (asset.status === 'PENDING_APPROVAL' && asset.jurisdiction) {
          this.loadKycCompliance(asset.id);
        }
      },
      error: () => { this.loading = false; this.loadError = true; this.cdr.markForCheck(); },
    });
  }

  loadDeployments(): void {
    this.deploymentsLoading = true;
    this.assetService.getDeployments(this.id).subscribe({
      next: (d) => {
        this.deployments = d;
        this.deploymentsLoading = false;
        this.cdr.markForCheck();
        if (d.length > 0) {
          if (this.asset?.onchainLevel === 'CONTROL' && !this.isSolanaSplStandard) {
            this.loadMintRules(d[0].id);
          }
          // The suite row is created when a deployment is CONFIRMED: asking for a PENDING / FAILED one
          // (or a stale first row) is a guaranteed 404 on every asset page.
          const suiteDeployment = d.find(x => x.deploymentStatus === 'CONFIRMED');
          if (this.isErc3643 && !this.isConfidential && suiteDeployment) {
            // T-REX suite/identity-registry/compliance/trusted-issuers/claim-topics are
            // plaintext-only — confidential deployments never get an Erc3643Suite row (see
            // ConfidentialService for the endpoints that actually apply to CONF_ERC3643).
            this.loadErc3643Data(suiteDeployment.id);
          }
          if (this.isVaultStandard) {
            this.loadLatestVaultNav(d[0].id);
          }
          this.loadGasSponsorship(d[0].id);
        }
      },
      error: () => { this.deploymentsLoading = false; this.cdr.markForCheck(); },
    });
  }

  // ── Gas Sponsorship ───────────────────────────────────────────────────────

  loadGasSponsorship(deploymentId: string): void {
    this.gasSponsorshipLoading = true;
    this.gasSponsorshipService.getEffectivePolicy(this.id, deploymentId).subscribe({
      next: (policy) => {
        this.effectiveGasPolicy = policy;
        this.gasSponsor = policy?.sponsor ?? 'ISSUER';
        this.gasMonthlyCapEth = policy?.monthlyCapEth != null ? Number(policy.monthlyCapEth) : 0.1;
        this.gasSponsorshipLoading = false;
        this.cdr.markForCheck();
        this.loadGasOnchain(deploymentId);
      },
      error: () => { this.gasSponsorshipLoading = false; this.cdr.markForCheck(); },
    });
  }

  private loadGasOnchain(deploymentId: string): void {
    this.gasOnchain = null;
    if (!this.effectiveGasPolicy) return;
    this.gasSponsorshipService.getOnchainStatus(this.id, deploymentId).subscribe({
      next: (status) => { this.gasOnchain = status; this.gasOnchainUnavailable = false; this.cdr.markForCheck(); },
      error: (err) => {
        this.gasOnchain = null;
        this.gasOnchainUnavailable = err?.status !== 404;
        this.cdr.markForCheck();
      },
    });
  }

  /** Wei (decimal string) → ETH with up to 6 decimals, bigint-exact. */
  formatWei(wei: string | null): string {
    if (wei == null) return '—';
    const v = BigInt(wei);
    const whole = v / 10n ** 18n;
    const frac = ((v % 10n ** 18n) / 10n ** 12n).toString().padStart(6, '0').replace(/0+$/, '');
    return frac ? `${whole}.${frac}` : whole.toString();
  }

  saveGasSponsorshipOverride(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.gasSponsorshipService.createForDeployment(this.id, depId, {
      sponsor: this.gasSponsor,
      monthlyCapEth: this.gasMonthlyCapEth ?? undefined,
    }).subscribe({
      next: (policy) => {
        this.effectiveGasPolicy = policy;
        this.snackBar.open('Gas sponsorship override saved.', 'OK', { duration: 3000 });
        this.cdr.markForCheck();
      },
      error: (err) => this.snackBar.open(err?.error?.message ?? 'Failed to save gas sponsorship override.', 'OK', { duration: 4000 }),
    });
  }

  deactivateGasSponsorshipOverride(): void {
    const policyId = this.effectiveGasPolicy?.id;
    const depId = this.primaryDeploymentId;
    if (!policyId || !depId || !confirm('Remove this deployment\'s gas sponsorship override? It will fall back to the issuer default, if any.')) return;
    this.gasSponsorshipService.deactivate(policyId).subscribe({
      next: () => {
        this.snackBar.open('Override removed — vouchers stop now; deactivate the policy on chain too.', 'OK', { duration: 5000 });
        this.loadGasSponsorship(depId);
      },
      error: (err) => this.snackBar.open(err?.error?.message ?? 'Failed to remove override.', 'OK', { duration: 4000 }),
    });
  }

  // ── Mint Control Rules ────────────────────────────────────────────────────

  loadMintRules(deploymentId: string): void {
    this.rulesLoading = true;
    this.mintControlService.listRules(this.id, deploymentId).subscribe({
      next: (rules) => { this.mintRules = rules; this.rulesLoading = false; this.cdr.markForCheck(); },
      error: () => { this.rulesLoading = false; this.cdr.markForCheck(); },
    });
  }

  openAddRuleDialog(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.dialog.open<AddressPickerDialogComponent, AddressPickerDialogData, string>(
      AddressPickerDialogComponent,
      { data: { mode: 'ANY', title: 'Select target address for rule' }, width: '560px' }
    ).afterClosed().subscribe(address => {
      if (!address) return;
      const typeInput = prompt('Rule type: MINT_ALLOWANCE, AUTO_APPROVE_TRANSFER, or AUTO_APPROVE_BURN');
      const ruleType = typeInput as RuleType;
      if (!['MINT_ALLOWANCE', 'AUTO_APPROVE_TRANSFER', 'AUTO_APPROVE_BURN'].includes(ruleType)) {
        this.snackBar.open('Invalid rule type.', 'OK', { duration: 3000 });
        return;
      }
      const maxAmountStr = prompt('Max amount (leave empty for unlimited):');
      this.mintControlService.createRule(this.id, depId, {
        targetAddress: address,
        ruleType,
        maxAmount: maxAmountStr || undefined,
      }).subscribe({
        next: (rule) => {
          this.mintRules = [...this.mintRules, rule];
          this.cdr.markForCheck();
          this.snackBar.open('Rule created.', 'OK', { duration: 2000 });
        },
        error: (err) => this.showActionError('Failed to create rule.', err),
      });
    });
  }

  deleteRule(rule: MintControlRule): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !confirm(`Deactivate rule for ${rule.targetAddress}?`)) return;
    this.mintControlService.deleteRule(this.id, depId, rule.id).subscribe({
      next: () => {
        this.mintRules = this.mintRules.filter(r => r.id !== rule.id);
        this.snackBar.open('Rule deactivated.', 'OK', { duration: 2000 });
      },
      error: (err) => this.showActionError('Failed to deactivate rule.', err),
    });
  }

  // ── ERC-3643 loaders ──────────────────────────────────────────────────────

  loadErc3643Data(deploymentId: string): void {
    this.loadSuite(deploymentId);
    this.loadIdentityRegistry(deploymentId);
    this.loadComplianceStatus(deploymentId);
    this.loadTrustedIssuers(deploymentId);
    this.loadClaimTopics(deploymentId);
  }

  loadSuite(deploymentId: string): void {
    this.suiteLoading = true;
    this.erc3643Service.getSuite(this.id, deploymentId).subscribe({
      next: (s) => { this.suite = s; this.suiteLoading = false; this.cdr.markForCheck(); },
      error: () => { this.suiteLoading = false; this.cdr.markForCheck(); },
    });
  }

  loadIdentityRegistry(deploymentId: string): void {
    this.irLoading = true;
    this.erc3643Service.getIdentityRegistry(this.id, deploymentId).subscribe({
      next: (entries) => { this.identityRegistry = entries ?? []; this.irLoading = false; this.cdr.markForCheck(); },
      error: () => { this.irLoading = false; this.cdr.markForCheck(); },
    });
  }

  loadComplianceStatus(deploymentId: string): void {
    this.complianceLoading = true;
    this.erc3643Service.getComplianceStatus(this.id, deploymentId).subscribe({
      next: (s) => { this.complianceStatus = s; this.complianceLoading = false; this.cdr.markForCheck(); },
      error: () => { this.complianceLoading = false; this.cdr.markForCheck(); },
    });
  }

  loadTrustedIssuers(deploymentId: string): void {
    this.issuersLoading = true;
    this.erc3643Service.getTrustedIssuers(this.id, deploymentId).subscribe({
      next: (issuers) => { this.trustedIssuers = issuers ?? []; this.issuersLoading = false; this.cdr.markForCheck(); },
      error: () => { this.issuersLoading = false; this.cdr.markForCheck(); },
    });
  }

  loadClaimTopics(deploymentId: string): void {
    this.topicsLoading = true;
    this.erc3643Service.getClaimTopics(this.id, deploymentId).subscribe({
      next: (topics) => { this.claimTopics = topics ?? []; this.topicsLoading = false; this.cdr.markForCheck(); },
      error: () => { this.topicsLoading = false; this.cdr.markForCheck(); },
    });
  }

  // ── ERC-3643 actions ──────────────────────────────────────────────────────

  openRegisterInvestorDialog(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    const chainConfigId = this.deployments.find(d => d.id === depId)?.chainConfigId ?? '';
    this.dialog.open(RegisterInvestorDialogComponent, { width: '440px', data: { chainConfigId } })
      .afterClosed()
      .subscribe((body: RegisterInvestorData | undefined) => {
        if (!body) return;
        this.withDualControl('IDENTITY_REGISTRATION', `Register ${body.walletAddress}`, (tokens) =>
          this.erc3643Service.registerInvestor(this.id, depId, body, tokens).subscribe({
            next: () => {
              this.loadIdentityRegistry(depId);
              this.snackBar.open('Investor registered.', 'OK', { duration: 2000 });
            },
            error: (err) => this.showActionError('Failed to register investor.', err),
          }), `POST /api/v1/assets/${this.id}/erc3643/${depId}/identity-registry`, body);
      });
  }

  removeInvestor(entry: IdentityRegistryEntry): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.withDualControl('IDENTITY_REGISTRATION', `Remove ${entry.walletAddress} from the identity registry`, (tokens) =>
      this.erc3643Service.removeInvestor(this.id, depId, entry.id, tokens).subscribe({
        next: () => {
          this.loadIdentityRegistry(depId);
          this.snackBar.open('Investor removed.', 'OK', { duration: 2000 });
        },
        error: (err) => this.showActionError('Failed to remove investor.', err),
      }), `DELETE /api/v1/assets/${this.id}/erc3643/${depId}/identity-registry/${entry.id}`);
  }

  openAddIssuerDialog(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.dialog.open(AddIssuerDialogComponent, { width: '440px' })
      .afterClosed()
      .subscribe((data: AddIssuerData | undefined) => {
        if (!data) return;
        this.erc3643Service.addTrustedIssuer(this.id, depId, data).subscribe({
          next: () => {
            this.loadTrustedIssuers(depId);
            this.snackBar.open('Trusted issuer added.', 'OK', { duration: 2000 });
          },
          error: (err) => this.showActionError('Failed to add trusted issuer.', err),
        });
      });
  }

  removeIssuer(issuer: TrustedIssuer): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !confirm(`Remove issuer ${issuer.issuerAddress}?`)) return;
    this.erc3643Service.removeTrustedIssuer(this.id, depId, issuer.id).subscribe({
      next: () => {
        this.trustedIssuers = this.trustedIssuers.filter(i => i.id !== issuer.id);
        this.snackBar.open('Trusted issuer removed.', 'OK', { duration: 2000 });
      },
      error: (err) => this.showActionError('Failed to remove trusted issuer.', err),
    });
  }

  openAddClaimTopicDialog(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.dialog.open(AddClaimTopicDialogComponent, { width: '360px' })
      .afterClosed()
      .subscribe((data: AddClaimTopicData | undefined) => {
        if (!data) return;
        this.erc3643Service.addClaimTopic(this.id, depId, data).subscribe({
          next: () => {
            this.loadClaimTopics(depId);
            this.snackBar.open('Claim topic added.', 'OK', { duration: 2000 });
          },
          error: (err) => this.showActionError('Failed to add claim topic.', err),
        });
      });
  }

  // ── Transaction history ───────────────────────────────────────────────────

  txHistory: TxRecord[] = [];
  txHistoryLoading = false;
  readonly txColumns = ['method', 'status', 'outcome', 'actor', 'created', 'block'];

  @ViewChild(MatTabGroup) private tabGroup?: MatTabGroup;

  isConfidentialForcedOp(tx: TxRecord): boolean {
    return tx.methodName === 'confidentialForcedTransfer' || tx.methodName === 'confidentialForceBurn';
  }

  /** Prefills the Compliance tab's forced-transfer / force-burn form from a correction that did
   *  not execute. The amount is left empty on purpose: the ordered amount already failed, so the
   *  operator must enter the corrected amount (and it goes through step-up + 4-eyes again). */
  reissueForcedOp(tx: TxRecord): void {
    const str = (v: unknown) => (typeof v === 'string' ? v : '');
    if (tx.methodName === 'confidentialForcedTransfer') {
      this.forceFrom = str(tx.params['from']);
      this.forceTo = str(tx.params['to']);
      this.forceAmount = '';
      this.forceReason = str(tx.params['legalBasis']);
    } else {
      this.forceBurnFrom = str(tx.params['from']);
      this.forceBurnAmount = '';
      this.forceBurnLegalBasis = str(tx.params['legalBasis']);
    }
    const idx = this.tabGroup?._tabs.toArray().findIndex((t) => t.textLabel === 'Compliance') ?? -1;
    if (this.tabGroup && idx >= 0) this.tabGroup.selectedIndex = idx;
    this.snackBar.open(
      `Correction prefilled (ordered ${str(tx.params['amount']) || '?'} was not executed) — enter the corrected amount.`,
      'OK', { duration: 5000 });
    this.cdr.markForCheck();
  }

  loadTxHistory(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.txHistoryLoading = true;
    this.txService.listTransactions(depId).subscribe({
      next: (page) => { this.txHistory = page.content; this.txHistoryLoading = false; this.cdr.markForCheck(); },
      error: () => { this.txHistoryLoading = false; this.cdr.markForCheck(); },
    });
  }

  // ── Indexed transfer history (token_transfer, via TokenHistoryController) ──

  transfers: TokenTransferResponse[] = [];
  transfersState: AsyncSectionStatus = 'pending';
  transfersPageIndex = 0;
  transfersPageSize = 20;
  transfersTotalElements = 0;

  readonly transferColumns: TableColumn[] = [
    { key: 'eventType', header: 'Event', cell: (t: TokenTransferResponse) => t.eventType },
    { key: 'fromAddress', header: 'From', cell: (t: TokenTransferResponse) => t.fromAddress ?? '—', type: 'mono' },
    { key: 'toAddress', header: 'To', cell: (t: TokenTransferResponse) => t.toAddress ?? '—', type: 'mono' },
    { key: 'amount', header: 'Amount', cell: (t: TokenTransferResponse) => t.amount, type: 'number' },
    { key: 'finalityStatus', header: 'Finality', cell: (t: TokenTransferResponse) => t.finalityStatus, type: 'badge' },
    { key: 'txHash', header: 'Tx Hash', cell: (t: TokenTransferResponse) => t.txHash, type: 'mono' },
    { key: 'blockNumber', header: 'Block', cell: (t: TokenTransferResponse) => `${t.blockNumber}`, type: 'number' },
    { key: 'occurredAt', header: 'Occurred', cell: (t: TokenTransferResponse) => t.occurredAt, type: 'date' },
  ];

  loadTransferHistory(): void {
    this.transfersState = 'pending';
    this.cdr.markForCheck();

    this.assetService.getTransferHistory(this.id, this.transfersPageIndex, this.transfersPageSize).subscribe({
      next: (page) => {
        this.transfers = page.content;
        this.transfersTotalElements = page.totalElements;
        this.transfersState = 'ready';
        this.cdr.markForCheck();
      },
      error: () => {
        this.transfersState = 'error';
        this.cdr.markForCheck();
      },
    });
  }

  onTransfersPage(event: PageEvent): void {
    this.transfersPageIndex = event.pageIndex;
    this.transfersPageSize = event.pageSize;
    this.loadTransferHistory();
  }

  // ── Regulatory admin actions ──────────────────────────────────────────────

  pauseToken(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !confirm('Pause all token transfers?')) return;
    const pause$ = this.isConfidential
      ? this.confidentialService.pause(this.id, depId)
      : this.erc3643Service.pause(this.id, depId);
    pause$.subscribe({
      next: (r) => this.txService.track(r.txId, 'Pause token'),
      error: (err) => this.showActionError('Failed to pause token.', err),
    });
  }

  unpauseToken(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    const unpause$ = this.isConfidential
      ? this.confidentialService.unpause(this.id, depId)
      : this.erc3643Service.unpause(this.id, depId);
    unpause$.subscribe({
      next: (r) => this.txService.track(r.txId, 'Unpause token'),
      error: (err) => this.showActionError('Failed to unpause token.', err),
    });
  }

  freezeAddr(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !this.freezeAddress) return;
    const addr = this.freezeAddress;
    const freeze$ = this.isConfidential
      ? this.confidentialService.setAddressFrozen(this.id, depId, addr, true)
      : this.erc3643Service.freezeAddress(this.id, depId, addr);
    freeze$.subscribe({
      next: (r) => { this.txService.track(r.txId, `Freeze ${addr.slice(0, 8)}…`); this.freezeAddress = ''; },
      error: (err) => this.showActionError('Failed to freeze address.', err),
    });
  }

  unfreezeAddr(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !this.freezeAddress) return;
    const addr = this.freezeAddress;
    // T3-16: step-up + second approver; the backend refuses while a Sperrvermerk covers the address.
    this.withDualControl('UNFREEZE', 'Unfreeze address', (tokens) => {
      const unfreeze$ = this.isConfidential
        ? this.confidentialService.setAddressFrozen(this.id, depId, addr, false, tokens)
        : this.erc3643Service.unfreezeAddress(this.id, depId, addr, tokens);
      unfreeze$.subscribe({
        next: (r) => { this.txService.track(r.txId, `Unfreeze ${addr.slice(0, 8)}…`); this.freezeAddress = ''; this.cdr.markForCheck(); },
        error: (err) => this.showActionError('Failed to unfreeze address.', err),
      });
    }, this.isConfidential
      ? `POST /api/v1/assets/${this.id}/deployments/${depId}/admin/confidential-unfreeze`
      : `POST /api/v1/assets/${this.id}/erc3643/${depId}/unfreeze`);
  }

  executeForceTransfer(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !this.forceFrom || !this.forceTo || !this.forceAmount) return;
    if (!this.isWholeAmount(this.forceAmount)) {
      this.snackBar.open('The amount must be a whole number greater than 0 (base units).', 'OK', { duration: 5000 });
      return;
    }
    if ((this.forceReason ?? '').trim().length < 10) {
      this.snackBar.open('The legal basis / reason needs at least 10 characters.', 'OK', { duration: 5000 });
      return;
    }
    const from = this.forceFrom, to = this.forceTo, amount = this.forceAmount.trim(), reason = this.forceReason.trim();
    if (!confirm(`Execute forced transfer of ${amount} from ${from} to ${this.holderLabel(to)}?`)) return;
    // Step-up + 4-eyes (FORCED_TRANSFER_EWG24). The destination must be an ACTIVE registered holder (P4C-2);
    // the confidential variant needs a Zama-relayer round-trip on the backend to encrypt the amount.
    this.withDualControl('FORCED_TRANSFER_EWG24', `Forced transfer of ${amount} to ${this.holderLabel(to)}`, (tokens) => {
      const forcedTransfer$ = this.isConfidential
        ? this.confidentialService.forcedTransfer(this.id, depId, { from, to, value: amount, legalBasis: reason }, tokens)
        : this.erc3643Service.forcedTransfer(this.id, depId, { from, to, amount, reason }, tokens);
      forcedTransfer$.subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Forced transfer');
          this.snackBar.open(`Forced transfer submitted to ${r.destinationHolder ?? this.holderLabel(to)}`, 'OK', { duration: 5000 });
          this.forceFrom = ''; this.forceTo = ''; this.forceAmount = ''; this.forceReason = '';
          this.cdr.markForCheck();
        },
        error: (err) => this.showActionError('Forced transfer failed.', err),
      });
    }, this.isConfidential
      ? `POST /api/v1/assets/${this.id}/deployments/${depId}/admin/confidential-forced-transfer`
      : `POST /api/v1/assets/${this.id}/erc3643/${depId}/forced-transfer`,
    this.isConfidential ? { from, to, value: amount, legalBasis: reason } : { from, to, amount, reason });
  }


  executeForceBurn(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !this.forceBurnFrom || !this.forceBurnAmount) return;
    if (!this.isWholeAmount(this.forceBurnAmount)) {
      this.snackBar.open('The amount must be a whole number greater than 0 (base units).', 'OK', { duration: 5000 });
      return;
    }
    if ((this.forceBurnLegalBasis ?? '').trim().length < 10) {
      this.snackBar.open('The legal basis needs at least 10 characters.', 'OK', { duration: 5000 });
      return;
    }
    const from = this.forceBurnFrom, amount = this.forceBurnAmount.trim(), legalBasis = this.forceBurnLegalBasis.trim();
    if (!confirm(`Force burn ${amount} from ${from}?`)) return;
    this.withDualControl('FORCE_BURN_EWG26', `Force burn of ${amount} from ${this.holderLabel(from)}`, (tokens) => {
      const forceBurn$ = this.isConfidential
        ? this.confidentialService.forceBurn(this.id, depId, { from, value: amount, legalBasis }, tokens)
        : this.erc3643Service.forceBurn(this.id, depId, { from, amount, legalBasis }, tokens);
      forceBurn$.subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Force burn');
          this.forceBurnFrom = ''; this.forceBurnAmount = ''; this.forceBurnLegalBasis = '';
          this.cdr.markForCheck();
        },
        error: (err) => this.showActionError('Forced burn failed.', err),
      });
    }, this.isConfidential
      ? `POST /api/v1/assets/${this.id}/deployments/${depId}/admin/force-burn-confidential`
      : `POST /api/v1/assets/${this.id}/erc3643/${depId}/force-burn`,
    this.isConfidential ? { from, value: amount, legalBasis } : { from, amount, legalBasis });
  }

  // ── Standard asset actions ────────────────────────────────────────────────

  loadHolders(): void {
    this.holdersLoading = true;
    this.assetService.getHoldersPaged(this.id).subscribe({
      next: (r) => {
        this.holders = r.holders; this.holdersTruncated = r.truncated; this.holdersTotal = r.total;
        this.holdersLoading = false; this.cdr.markForCheck();
      },
      error: () => { this.holdersLoading = false; this.cdr.markForCheck(); },
    });
  }

  /** A statement of the holder's current entry, e-mailed to the holder (§ 19 (1) eWpG, on request). */
  issueStatement(holder: AssetHolder): void {
    if (!holder.id || this.issuingStatementFor) return;
    this.issuingStatementFor = holder.id;
    this.statementService.issue(holder.id).subscribe({
      next: (statement) => {
        this.issuingStatementFor = null;
        this.snackBar.open(
          statement.deliveryStatus === 'DELIVERED' ? 'Statement sent to the holder.' : 'Statement issued, but not delivered.',
          'Dismiss', { duration: 5000 });
        this.cdr.markForCheck();
      },
      error: (err) => {
        this.issuingStatementFor = null;
        this.showActionError('No statement could be issued for this entry.', err);
        this.cdr.markForCheck();
      },
    });
  }

  approve(): void {
    this.assetService.approveAsset(this.id).subscribe({
      next: () => this.loadAsset(),
      error: (err) => this.showActionError('Failed to approve asset.', err),
    });
  }

  issue(): void {
    this.assetService.issueAsset(this.id).subscribe({
      next: () => this.loadAsset(),
      error: (err) => this.showActionError('Failed to issue asset.', err),
    });
  }

  suspend(): void {
    this.assetService.suspendAsset(this.id).subscribe({
      next: () => this.loadAsset(),
      error: (err) => this.showActionError('Failed to suspend asset.', err),
    });
  }

  /** Correction path for a wrongful suspend — moves the asset back to ISSUED. */
  reactivate(): void {
    this.assetService.reactivateAsset(this.id).subscribe({
      next: () => this.loadAsset(),
      error: (err) => this.showActionError('Failed to reactivate asset.', err),
    });
  }

  /** T3-01: legal basis + reference, then step-up + second approver (`ASSET_REDEMPTION`). */
  redeem(): void {
    this.dialog.open(RedeemAssetDialogComponent, {
      data: { assetName: this.asset?.name ?? 'asset' },
      width: '520px',
      disableClose: true,
    }).afterClosed().subscribe((body: RedeemAssetDialogResult | undefined) => {
      if (!body) return;
      this.withDualControl('ASSET_REDEMPTION', 'Asset redemption', (tokens) =>
        this.assetService.redeemAsset(this.id, body, tokens).subscribe({
          next: () => this.loadAsset(),
          error: (err) => this.showActionError('Failed to redeem asset.', err),
        }), `POST /api/v1/assets/${this.id}/redeem`);
    });
  }

  /** Opens the step-up dialog for a 4-eyes action and runs `action` with both tokens. */
  private withDualControl(action: string, reason: string, run: (tokens: DualControlTokens) => void,
                          target?: string, targetBody?: unknown): void {
    this.dialog.open(StepUpDialogComponent, {
      data: { requireDualControl: true, reason, action, target, targetBody },
      width: '500px',
      disableClose: true,
    }).afterClosed().subscribe((result: StepUpDialogResult | undefined) => {
      if (result?.stepUpToken && result.dualControlToken) {
        run({ stepUpToken: result.stepUpToken, dualControlToken: result.dualControlToken });
      }
    });
  }

  whitelistAddress = '';

  /** Tokens with a holder whitelist the registry can change: the ERC-20/721/1155 and vault family, and ERC-3525. */
  get canWhitelistHolders(): boolean {
    switch (this.asset?.tokenStandard) {
      case 'ERC20': case 'ERC721': case 'ERC1155': case 'ERC4626': case 'ERC7540': case 'ERC3525': return true;
      default: return false;
    }
  }

  setWhitelisted(whitelisted: boolean): void {
    const depId = this.primaryDeploymentId;
    const address = this.whitelistAddress;
    if (!depId || !address) return;
    const verb = whitelisted ? 'Whitelist' : 'Remove from the whitelist';
    const erc3525 = this.isErc3525;
    const path = erc3525
      ? `/api/v1/deployments/${depId}/holders/${whitelisted ? 'whitelist' : 'unwhitelist'}`
      : `/api/v1/assets/${this.id}/deployments/${depId}/admin/${whitelisted ? 'whitelist' : 'unwhitelist'}`;
    this.withDualControl('WHITELIST_CHANGE', `${verb}: ${this.holderLabel(address)}`, (tokens) => {
      const call = erc3525
        ? this.slotService.setHolderWhitelisted(depId, address, whitelisted, tokens)
        : this.assetService.setWhitelisted(this.id, depId, address, whitelisted, tokens);
      call.subscribe({
        next: (r) => {
          this.txService.track(r.txId, whitelisted ? 'Whitelist' : 'Remove from whitelist');
          this.snackBar.open(`${verb}: submitted.`, 'OK', { duration: 5000 });
          this.whitelistAddress = '';
          this.cdr.markForCheck();
        },
        error: (err) => this.showActionError(`${verb} failed.`, err),
      });
    }, `POST ${path}`, { address });
  }

  isWholeAmount(v: string | null): boolean {
    return /^[1-9]\d*$/.test((v ?? '').trim());
  }

  mintTokens(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !this.mintAddress || !this.isWholeAmount(this.mintAmount)) return;
    const body = { toAddress: this.mintAddress, amount: this.mintAmount!.trim() };
    // P4C-2: mint needs step-up + a second approver, and the recipient must be a registered holder.
    this.withDualControl('ISSUER_MINT', `Mint ${body.amount} tokens to ${this.mintHolderLabel(body.toAddress)}`, (tokens) =>
      this.assetService.mint(this.id, depId, body, tokens).subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Mint');
          this.snackBar.open(`Mint submitted to ${r.destinationHolder ?? body.toAddress}`, 'OK', { duration: 5000 });
          this.mintAddress = '';
          this.mintAmount = null;
          this.loadHolders();
        },
        error: (err) => this.showActionError('Mint failed.', err),
      }), `POST /api/v1/assets/${this.id}/deployments/${depId}/issuer/mint`, body);
  }

  /** Register holders (wallet) selectable as mint recipients; `holders` carries the register rows. */
  get mintRecipients(): { walletAddress: string }[] {
    return this.holders
      .map(h => ({ walletAddress: h.address }))
      .filter(h => !!h.walletAddress);
  }

  isRecipient(address: string): boolean {
    return this.mintRecipients.some(h => h.walletAddress === address);
  }

  private mintHolderLabel(address: string): string {
    return this.holderLabel(address);
  }

  /** Short address form; the register holder's investor id is not resolvable client-side. */
  holderLabel(address: string): string {
    return address.length > 14 ? `${address.slice(0, 8)}…${address.slice(-6)}` : address;
  }

  burnTokens(): void {
    const depId = this.primaryDeploymentId;
    if (!depId || !this.burnAddress || !this.isWholeAmount(this.burnAmount)) return;
    const body = { fromAddress: this.burnAddress, amount: this.burnAmount!.trim() };
    // T3-01: burning from any address is a §26 Einziehung — step-up + second approver.
    this.withDualControl('ISSUER_BURN_EWG26', 'Burn tokens', (tokens) =>
      this.assetService.burn(this.id, depId, body, tokens).subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Burn');
          this.burnAddress = '';
          this.burnAmount = null;
          this.loadHolders();
        },
        error: (err) => this.showActionError('Burn failed.', err),
      }), `POST /api/v1/assets/${this.id}/deployments/${depId}/issuer/burn`, body);
  }

  // ── KYC Compliance ────────────────────────────────────────────────────────

  loadKycCompliance(assetId: string): void {
    this.kycComplianceLoading = true;
    this.assetService.getKycCompliance(assetId).subscribe({
      next: (c) => { this.kycCompliance = c; this.kycComplianceLoading = false; this.cdr.markForCheck(); },
      error: () => { this.kycComplianceLoading = false; this.cdr.markForCheck(); },
    });
  }

  jurisdictionLabel(jur: string): string {
    const labels: Record<string, string> = {
      DE_EWPG: 'DE — eWpG / BaFin',
      LU_CSSF: 'LU — CSSF',
      FR_AMF: 'FR — AMF',
      LI_TVTG: 'LI — TVTG / FMA',
    };
    return labels[jur] ?? jur;
  }

  // ── Term Sheet ────────────────────────────────────────────────────────────

  loadTermSheetDocs(): void {
    this.tsLoading = true;
    this.assetService.listDocuments(this.id).subscribe({
      next: docs => { this.termSheetDocs = docs; this.tsLoading = false; this.cdr.markForCheck(); },
      error: () => { this.tsLoading = false; this.cdr.markForCheck(); },
    });
  }

  onTermSheetFileSelected(event: Event): void {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (!file) return;
    this.tsUploading = true;
    // On an issued asset the public term sheet can only be replaced by an approved amendment.
    const issued = !!this.asset && ['ISSUED', 'SUSPENDED', 'REDEMPTION_PENDING', 'REDEEMED'].includes(this.asset.status);
    if (issued) {
      this.tsUploading = false;
      this.withDualControl('TERM_SHEET_AMENDMENT', `Amend the term sheet of ${this.asset?.name ?? 'this asset'}`, (tokens) => {
        this.tsUploading = true;
        this.cdr.markForCheck();
        this.assetService.amendTermSheet(this.id, file, tokens).subscribe({
          next: () => {
            this.tsUploading = false;
            this.cdr.markForCheck();
            this.snackBar.open('Term sheet amended; the previous version is kept as superseded.', 'OK', { duration: 5000 });
            this.loadTermSheetDocs();
          },
          error: (err) => {
            this.tsUploading = false;
            this.cdr.markForCheck();
            this.snackBar.open(err?.error?.message ?? 'The amendment was refused.', 'Close', { duration: 6000 });
          },
        });
      }, `POST /api/v1/assets/${this.id}/documents/term-sheet-amendment`);
      return;
    }
    this.assetService.uploadDocument(this.id, file).subscribe({
      next: doc => {
        this.termSheetDocs = [doc, ...this.termSheetDocs];
        this.tsUploading = false;
        if (this.asset) this.asset.hasTermSheet = true;
        this.cdr.markForCheck();
        this.snackBar.open('Term sheet uploaded.', 'OK', { duration: 3000 });
      },
      error: () => {
        this.tsUploading = false;
        this.cdr.markForCheck();
        this.snackBar.open('Upload failed.', 'Close', { duration: 4000 });
      },
    });
  }

  syncTermSheetFromChain(): void {
    const depId = this.primaryDeploymentId;
    if (!depId) return;
    this.tsSyncing = true;
    this.assetService.syncFromChain(this.id, depId).subscribe({
      next: doc => {
        this.termSheetDocs = [doc, ...this.termSheetDocs];
        this.tsSyncing = false;
        if (this.asset) this.asset.hasTermSheet = true;
        this.cdr.markForCheck();
        this.snackBar.open('Term sheet synced from chain.', 'OK', { duration: 3000 });
      },
      error: () => {
        this.tsSyncing = false;
        this.cdr.markForCheck();
        this.snackBar.open('Sync failed.', 'Close', { duration: 4000 });
      },
    });
  }

  downloadTermSheet(doc: AssetDocument): void {
    this.assetService.downloadDocument(this.id, doc.id).subscribe({
      next: (blob) => this.download(blob, doc.fileName ?? 'term_sheet'),
      error: (err) => this.showActionError('Failed to download term sheet.', err),
    });
  }

  exportHolderRegister(): void {
    this.assetService.exportHolders(this.id).subscribe({
      next: blob => {
        this.download(blob, `holder-register-${this.id}.csv`);
      },
      error: () => this.snackBar.open('Failed to export holder register.', 'Close', { duration: 4000 }),
    });
  }

  deleteTermSheet(doc: AssetDocument): void {
    if (!confirm('Delete this document?')) return;
    this.assetService.deleteDocument(this.id, doc.id).subscribe({
      next: () => {
        this.termSheetDocs = this.termSheetDocs.filter(d => d.id !== doc.id);
        if (this.termSheetDocs.length === 0 && this.asset) this.asset.hasTermSheet = false;
        this.snackBar.open('Document deleted.', 'OK', { duration: 2000 });
      },
      error: (err) => this.showActionError('Failed to delete document.', err),
    });
  }

  pickAddress(mode: 'WALLET' | 'CONTRACT' | 'ANY', title: string, callback: (addr: string) => void): void {
    this.dialog.open<AddressPickerDialogComponent, AddressPickerDialogData, string>(
      AddressPickerDialogComponent,
      { data: { mode, title }, width: '560px' }
    ).afterClosed().subscribe(addr => { if (addr) callback(addr); });
  }

  edit(): void {
    this.router.navigate(['/assets', this.id, 'edit']);
  }

  goBack(): void {
    this.router.navigate(['/assets']);
  }

  private showActionError(fallback: string, error: { error?: { message?: string } }): void {
    this.snackBar.open(error?.error?.message ?? fallback, 'Dismiss', { duration: 5000 });
  }

  private download(blob: Blob, filename: string): void {
    downloadBlob(blob, filename);
  }
}
