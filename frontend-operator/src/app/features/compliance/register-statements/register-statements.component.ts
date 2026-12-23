import { ChangeDetectionStrategy, ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { PageEvent } from '@angular/material/paginator';
import { MatSnackBar } from '@angular/material/snack-bar';
import { AsyncSectionStatus, DataTableComponent, PageHeaderComponent, TableColumn } from '@registerwerk/ui';

import {
  RegisterStatement,
  RegisterStatementService,
  STATEMENT_OCCASIONS,
  StatementDeliveryStatus,
} from '../../../core/api/register-statement.service';
import { AuthService } from '../../../core/auth/auth.service';

/** Every statement the register issued, with its delivery state, and a way to issue a fresh one. */
@Component({
  selector: 'app-register-statements',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatButtonToggleModule, DataTableComponent, PageHeaderComponent],
  template: `
    <app-page-header
      title="Register Statements"
      subtitle="Statements sent to single-entry holders (§ 19 eWpG). Failed e-mail deliveries are retried every hour." />

    <mat-button-toggle-group [value]="filter" (change)="show($event.value)" aria-label="Delivery status"
                             style="margin-bottom:16px">
      <mat-button-toggle value="ALL">All</mat-button-toggle>
      <mat-button-toggle value="FAILED">Not delivered</mat-button-toggle>
      <mat-button-toggle value="DELIVERED">Delivered</mat-button-toggle>
    </mat-button-toggle-group>

    <rw-data-table
      [columns]="columns"
      [rows]="statements"
      [state]="state"
      (retry)="load()"
      [showFilter]="false"
      emptyMessage="No statements to show."
      paginationMode="server"
      [totalItems]="total"
      [pageIndex]="pageIndex"
      [pageSize]="pageSize"
      (page)="onPage($event)"
      [actionsTemplate]="canIssue ? rowActions : undefined">
    </rw-data-table>

    <ng-template #rowActions let-statement>
      <button type="button" mat-button [disabled]="issuing" (click)="issueAgain(statement)">Issue again</button>
    </ng-template>
  `,
})
export class RegisterStatementsComponent implements OnInit {
  private readonly service = inject(RegisterStatementService);
  private readonly auth = inject(AuthService);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  statements: RegisterStatement[] = [];
  state: AsyncSectionStatus = 'pending';
  filter: StatementDeliveryStatus | 'ALL' = 'ALL';
  pageIndex = 0;
  pageSize = 20;
  total = 0;
  issuing = false;

  /** The backend enforces it; hiding the button only avoids offering a refusal. */
  readonly canIssue = this.auth.hasRole('REGISTRY_ADMIN') || this.auth.hasRole('COMPLIANCE_OFFICER');

  readonly columns: TableColumn[] = [
    { key: 'issuedAt', header: 'Issued', type: 'date', sortable: false, cell: (s: RegisterStatement) => s.issuedAt },
    { key: 'holder', header: 'Holder', sortable: false, cell: (s: RegisterStatement) => s.investorName ?? s.investorId },
    { key: 'asset', header: 'Asset', sortable: false, cell: (s: RegisterStatement) => s.assetName ?? s.assetId },
    { key: 'trigger', header: 'Occasion', sortable: false, cell: (s: RegisterStatement) => STATEMENT_OCCASIONS[s.trigger] },
    { key: 'delivery', header: 'Delivery', type: 'badge', sortable: false, cell: (s: RegisterStatement) => s.deliveryStatus },
    { key: 'problem', header: 'Problem', sortable: false, cell: (s: RegisterStatement) => s.deliveryError ?? '—' },
    { key: 'id', header: 'Verification no.', type: 'mono', sortable: false, cell: (s: RegisterStatement) => s.id },
  ];

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.state = 'pending';
    this.cdr.markForCheck();
    this.service.list(this.filter === 'ALL' ? null : this.filter, this.pageIndex, this.pageSize).subscribe({
      next: (page) => {
        this.statements = page.content;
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

  show(filter: StatementDeliveryStatus | 'ALL'): void {
    this.filter = filter;
    this.pageIndex = 0;
    this.load();
  }

  onPage(event: PageEvent): void {
    this.pageIndex = event.pageIndex;
    this.pageSize = event.pageSize;
    this.load();
  }

  issueAgain(statement: RegisterStatement): void {
    if (this.issuing) return;
    this.issuing = true;
    this.service.issue(statement.holderId).subscribe({
      next: (issued) => {
        this.issuing = false;
        this.snackBar.open(
          issued.deliveryStatus === 'DELIVERED' ? 'New statement sent.' : 'New statement issued, but not delivered.',
          'Dismiss', { duration: 5000 });
        this.load();
      },
      error: (err) => {
        this.issuing = false;
        this.snackBar.open(err?.error?.message ?? 'No statement could be issued for this entry.', 'Dismiss', { duration: 6000 });
        this.cdr.markForCheck();
      },
    });
  }
}
