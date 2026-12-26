import { ChangeDetectorRef, Component, OnInit, Input, ViewChild, inject } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { MatTabGroup, MatTabsModule } from '@angular/material/tabs';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatTableModule } from '@angular/material/table';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatDividerModule } from '@angular/material/divider';
import { MatTooltipModule } from '@angular/material/tooltip';
import { MatSnackBar } from '@angular/material/snack-bar';
import { DatePipe, DecimalPipe } from '@angular/common';
import { MatDialogModule, MatDialog } from '@angular/material/dialog';
import { AddressComponent } from '../../../shared/components/address.component';
import { AssetService } from '../../../core/api/asset.service';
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
import { Asset, AssetDeployment, AssetHolder, KycComplianceResponse, VAULT_STANDARDS, TokenTransferResponse } from '../../../core/models';

import { StatusBadgeComponent, ChainNamePipe, DataTableComponent, TableColumn, downloadBlob } from '@registerwerk/ui';
import { PageEvent } from '@angular/material/paginator';
import { HolderSyncBannerComponent } from './holder-sync-banner.component';
import { TransactionService, TxRecord } from '../../../core/api/transaction.service';
import { ConfidentialViewerPanelComponent } from '../../../shared/components/confidential-viewer-panel/confidential-viewer-panel.component';
import { AuthService } from '../../../core/auth/auth.service';
import { AsyncSectionStatus } from '../../../core/async/async-section';
import { RegisterStatementService } from '../../../core/api/register-statement.service';
import { RedeemAssetDialogComponent, RedeemAssetDialogResult } from './redeem-asset-dialog.component';
import { TermSheetTabComponent } from './tabs/term-sheet-tab.component';
import { MintControlTabComponent } from './tabs/mint-control-tab.component';
import { GasSponsorshipTabComponent } from './tabs/gas-sponsorship-tab.component';
import { TrexSuiteTabComponent } from './tabs/trex-suite-tab.component';
import { IdentityRegistryTabComponent } from './tabs/identity-registry-tab.component';
import { ComplianceTabComponent } from './tabs/compliance-tab.component';
import { TrustedIssuersTabComponent } from './tabs/trusted-issuers-tab.component';
import { ClaimTopicsTabComponent } from './tabs/claim-topics-tab.component';
import { TransactionsTabComponent } from './tabs/transactions-tab.component';
import { withDualControl } from './tabs/tab-shared';

@Component({
  selector: 'app-asset-detail',
  standalone: true,
  imports: [
    RouterLink,
    MatTabsModule,
    MatButtonModule,
    MatIconModule,
    MatTableModule,
    MatProgressSpinnerModule,
    MatDividerModule,
    MatTooltipModule,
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
    TermSheetTabComponent,
    MintControlTabComponent,
    GasSponsorshipTabComponent,
    TrexSuiteTabComponent,
    IdentityRegistryTabComponent,
    ComplianceTabComponent,
    TrustedIssuersTabComponent,
    ClaimTopicsTabComponent,
    TransactionsTabComponent,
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
          <app-term-sheet-tab [asset]="asset" [deployments]="deployments" [canMutate]="canMutate" />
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
            <app-mint-control-tab [asset]="asset" [deploymentId]="primaryDeploymentId" [holders]="holders"
              (holdersChanged)="loadHolders()" />
          </mat-tab>
        }

        <!-- Gas Sponsorship (any deployed asset — backs the on-chain EwpgPaymaster) -->
        @if (canMutate && deployments.length > 0) {
          <mat-tab label="Gas Sponsorship">
            <app-gas-sponsorship-tab [assetId]="id" [deploymentId]="primaryDeploymentId!" [canMutate]="canMutate" />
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
            <app-trex-suite-tab [assetId]="id" [suiteDeploymentId]="suiteDeploymentId" />
          </mat-tab>

          <!-- Identity Registry -->
          <mat-tab label="Identity Registry">
            <app-identity-registry-tab [assetId]="id" [deploymentId]="primaryDeploymentId"
              [suiteDeploymentId]="suiteDeploymentId" [chainConfigId]="primaryChainConfigId" [canMutate]="canMutate" />
          </mat-tab>
          }

          <!-- Compliance / Regulatory Actions. The compliance-status panel (investor limits,
               active T-REX modules) is plaintext-suite-specific; the admin-actions panel below it
               applies to both — its buttons are routed to the plaintext or confidential-specific
               backend endpoints in the component (see isConfidential branches in pauseToken() etc). -->
          <mat-tab label="Compliance">
            <app-compliance-tab [assetId]="id" [deploymentId]="primaryDeploymentId"
              [suiteDeploymentId]="suiteDeploymentId" [isConfidential]="isConfidential"
              [canMutate]="canMutate" [holders]="holders" />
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
            <app-trusted-issuers-tab [assetId]="id" [deploymentId]="primaryDeploymentId"
              [suiteDeploymentId]="suiteDeploymentId" [canMutate]="canMutate" />
          </mat-tab>

          <!-- Claim Topics -->
          <mat-tab label="Claim Topics">
            <app-claim-topics-tab [assetId]="id" [deploymentId]="primaryDeploymentId"
              [suiteDeploymentId]="suiteDeploymentId" [canMutate]="canMutate" />
          </mat-tab>
          }

          <!-- Transactions tab — always shown for ERC-3643 assets -->
          <mat-tab label="Transactions">
            <app-transactions-tab [deploymentId]="primaryDeploymentId" [canMutate]="canMutate"
              (reissue)="reissueForcedOp($event)" />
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
  private readonly vaultService = inject(VaultService);
  private readonly txService = inject(TransactionService);
  private readonly router = inject(Router);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);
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

  kycCompliance: KycComplianceResponse | null = null;
  kycComplianceLoading = false;

  @ViewChild(MatTabGroup) private tabGroup?: MatTabGroup;
  @ViewChild(ComplianceTabComponent) private complianceTab?: ComplianceTabComponent;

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

  get primaryChainConfigId(): string {
    return this.deployments[0]?.chainConfigId ?? '';
  }

  /** The deployment whose T-REX suite the tabs list. The suite row is created when a deployment is
   *  CONFIRMED, and confidential deployments never get one. */
  get suiteDeploymentId(): string | null {
    if (!this.isErc3643 || this.isConfidential) return null;
    return this.deployments.find((d) => d.deploymentStatus === 'CONFIRMED')?.id ?? null;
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
        if (d.length > 0 && this.isVaultStandard) {
          this.loadLatestVaultNav(d[0].id);
        }
      },
      error: () => { this.deploymentsLoading = false; this.cdr.markForCheck(); },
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

  /** A confidential correction did not execute: prefill it on the Compliance tab and show that tab. */
  reissueForcedOp(tx: TxRecord): void {
    this.complianceTab?.prefill(tx);
    const idx = this.tabGroup?._tabs.toArray().findIndex((t) => t.textLabel === 'Compliance') ?? -1;
    if (this.tabGroup && idx >= 0) this.tabGroup.selectedIndex = idx;
    this.cdr.markForCheck();
  }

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
      withDualControl(this.dialog, 'ASSET_REDEMPTION', 'Asset redemption', (tokens) =>
        this.assetService.redeemAsset(this.id, body, tokens).subscribe({
          next: () => this.loadAsset(),
          error: (err) => this.showActionError('Failed to redeem asset.', err),
        }), `POST /api/v1/assets/${this.id}/redeem`);
    });
  }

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

  exportHolderRegister(): void {
    this.assetService.exportHolders(this.id).subscribe({
      next: blob => {
        downloadBlob(blob, `holder-register-${this.id}.csv`);
      },
      error: () => this.snackBar.open('Failed to export holder register.', 'Close', { duration: 4000 }),
    });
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
}
