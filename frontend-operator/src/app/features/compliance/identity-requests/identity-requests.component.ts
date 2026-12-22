import { ChangeDetectionStrategy, ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { PageEvent } from '@angular/material/paginator';
import { MatSnackBar } from '@angular/material/snack-bar';
import { AsyncSectionStatus, DataTableComponent, PageHeaderComponent, TableColumn } from '@registerwerk/ui';

import { Erc3643Service } from '../../../core/api/erc3643.service';
import {
  IdentityRegistrationRequest,
  IdentityRequestService,
  IdentityRequestStatus,
} from '../../../core/api/identity-request.service';
import { AuthService } from '../../../core/auth/auth.service';
import {
  RegisterInvestorData,
  RegisterInvestorDialogComponent,
  RegisterInvestorPrefill,
} from '../../assets/asset-detail/register-investor-dialog.component';
import { StepUpDialogComponent, StepUpDialogResult } from '../../../shared/components/step-up/step-up-dialog.component';
import { RejectIdentityRequestDialogComponent } from './reject-identity-request-dialog.component';

/**
 * Companies waiting to have a wallet entered in a token's identity registry. Registering is the same
 * four-eyes action as on the asset page and closes the request; rejecting records a reason.
 */
@Component({
  selector: 'app-identity-requests',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatButtonToggleModule, MatIconModule, DataTableComponent, PageHeaderComponent],
  template: `
    <app-page-header
      title="Wallet Registrations"
      subtitle="Companies asking to have a wallet entered in a token's identity registry (ERC-3643)" />

    <mat-button-toggle-group [value]="status" (change)="show($event.value)" aria-label="Request status"
                             style="margin-bottom:16px">
      <mat-button-toggle value="OPEN">Waiting</mat-button-toggle>
      <mat-button-toggle value="REGISTERED">Registered</mat-button-toggle>
      <mat-button-toggle value="REJECTED">Rejected</mat-button-toggle>
    </mat-button-toggle-group>

    <rw-data-table
      [columns]="columns"
      [rows]="requests"
      [state]="state"
      (retry)="load()"
      [showFilter]="false"
      emptyMessage="No requests with this status."
      paginationMode="server"
      [totalItems]="total"
      [pageIndex]="pageIndex"
      [pageSize]="pageSize"
      (page)="onPage($event)"
      [actionsTemplate]="status === 'OPEN' && canReject ? rowActions : undefined">
    </rw-data-table>

    <ng-template #rowActions let-request>
      @if (canRegister) {
        <button type="button" mat-stroked-button color="primary" (click)="register(request)">
          <mat-icon>how_to_reg</mat-icon>
          Register
        </button>
      }
      <button type="button" mat-button color="warn" (click)="reject(request)">Reject</button>
    </ng-template>
  `,
})
export class IdentityRequestsComponent implements OnInit {
  private readonly service = inject(IdentityRequestService);
  private readonly erc3643 = inject(Erc3643Service);
  private readonly auth = inject(AuthService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  requests: IdentityRegistrationRequest[] = [];
  state: AsyncSectionStatus = 'pending';
  status: IdentityRequestStatus = 'OPEN';
  pageIndex = 0;
  pageSize = 20;
  total = 0;

  /** The backend enforces both; hiding the buttons only avoids offering a refusal. */
  readonly canRegister = this.auth.hasRole('REGISTRY_ADMIN');
  readonly canReject = this.canRegister || this.auth.hasRole('COMPLIANCE_OFFICER');

  readonly columns: TableColumn[] = [
    { key: 'company', header: 'Company', sortable: false, cell: (r: IdentityRegistrationRequest) => r.entityName ?? r.entityId },
    { key: 'asset', header: 'Asset', sortable: false, cell: (r: IdentityRegistrationRequest) => r.assetName ?? r.assetId },
    { key: 'network', header: 'Network', sortable: false, cell: (r: IdentityRegistrationRequest) => [r.chain, r.network].filter(Boolean).join(' · ') },
    { key: 'wallet', header: 'Wallet', type: 'mono', sortable: false, cell: (r: IdentityRegistrationRequest) => r.walletAddress },
    { key: 'note', header: 'Note / reason', sortable: false, cell: (r: IdentityRegistrationRequest) => r.decisionReason ?? r.note ?? '—' },
    { key: 'requestedAt', header: 'Requested', type: 'date', sortable: false, cell: (r: IdentityRegistrationRequest) => r.requestedAt },
  ];

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.state = 'pending';
    this.cdr.markForCheck();
    this.service.list(this.status, this.pageIndex, this.pageSize).subscribe({
      next: (page) => {
        this.requests = page.content;
        this.total = page.totalElements;
        this.state = 'ready';
        this.cdr.markForCheck();
      },
      error: () => {
        this.state = 'error';
        this.cdr.markForCheck();
      },
    });
  }

  show(status: IdentityRequestStatus): void {
    this.status = status;
    this.pageIndex = 0;
    this.load();
  }

  onPage(event: PageEvent): void {
    this.pageIndex = event.pageIndex;
    this.pageSize = event.pageSize;
    this.load();
  }

  register(request: IdentityRegistrationRequest): void {
    this.dialog.open<RegisterInvestorDialogComponent, RegisterInvestorPrefill, RegisterInvestorData>(
      RegisterInvestorDialogComponent, {
        width: '440px',
        data: {
          walletAddress: request.walletAddress,
          legalEntityId: request.entityId,
          chainConfigId: request.chainConfigId ?? '',
        },
      }).afterClosed().subscribe((body) => {
        if (body) this.confirmRegistration(request, body);
      });
  }

  reject(request: IdentityRegistrationRequest): void {
    this.dialog.open<RejectIdentityRequestDialogComponent, { company: string }, string>(
      RejectIdentityRequestDialogComponent,
      { width: '440px', data: { company: request.entityName ?? 'The company' } },
    ).afterClosed().subscribe((reason) => {
      if (!reason) return;
      this.service.reject(request.id, reason).subscribe({
        next: () => {
          this.snackBar.open('Request rejected.', 'Dismiss', { duration: 4000 });
          this.load();
        },
        error: (err) => this.fail('Failed to reject the request.', err),
      });
    });
  }

  private confirmRegistration(request: IdentityRegistrationRequest, body: RegisterInvestorData): void {
    const path = `/api/v1/assets/${request.assetId}/erc3643/${request.deploymentId}/identity-registry`;
    this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Register a wallet for ${request.entityName ?? request.entityId}`,
        action: 'IDENTITY_REGISTRATION',
        target: `POST ${path}`,
        targetBody: body,
      },
      width: '500px',
      disableClose: true,
    }).afterClosed().subscribe((result: StepUpDialogResult | undefined) => {
      if (!result?.stepUpToken || !result.dualControlToken) return;
      const tokens = { stepUpToken: result.stepUpToken, dualControlToken: result.dualControlToken };
      this.erc3643.registerInvestor(request.assetId, request.deploymentId, body, tokens).subscribe({
        next: () => {
          this.snackBar.open('Wallet registered.', 'Dismiss', { duration: 4000 });
          this.load();
        },
        error: (err) => this.fail('Failed to register the wallet.', err),
      });
    });
  }

  private fail(message: string, err: { error?: { message?: string } }): void {
    this.snackBar.open(err?.error?.message ?? message, 'Dismiss', { duration: 6000 });
  }
}
