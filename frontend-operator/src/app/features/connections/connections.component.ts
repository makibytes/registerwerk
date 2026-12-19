import { ChangeDetectionStrategy, ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { PageEvent } from '@angular/material/paginator';
import { AsyncSectionStatus, DataTableComponent, PageHeaderComponent, TableColumn } from '@registerwerk/ui';
import { ConnectionService } from '../../core/api/connection.service';
import { Connection } from '../../core/models';

/** The operator's view of who agreed to deal with whom on the primary market. Read only. */
@Component({
  selector: 'app-connections',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DataTableComponent, PageHeaderComponent],
  template: `
    <app-page-header
      title="Connections"
      subtitle="Requests from issuers to investors, and what became of them. Every step is in the audit log." />
    <rw-data-table
      [columns]="columns"
      [rows]="connections"
      [state]="state"
      (retry)="load()"
      [showFilter]="false"
      emptyMessage="No connection has been requested yet."
      paginationMode="server"
      [totalItems]="total"
      [pageIndex]="pageIndex"
      [pageSize]="pageSize"
      (page)="onPage($event)">
    </rw-data-table>
  `,
})
export class ConnectionsComponent implements OnInit {
  private readonly service = inject(ConnectionService);
  private readonly cdr = inject(ChangeDetectorRef);

  connections: Connection[] = [];
  state: AsyncSectionStatus = 'pending';
  pageIndex = 0;
  pageSize = 20;
  total = 0;

  readonly columns: TableColumn[] = [
    { key: 'issuer', header: 'Issuer', sortable: false, cell: (c: Connection) => `${c.requester.name} (${c.requester.entityNumber})` },
    { key: 'investor', header: 'Investor', sortable: false, cell: (c: Connection) => `${c.target.name} (${c.target.entityNumber})` },
    { key: 'status', header: 'Status', type: 'badge', sortable: false, cell: (c: Connection) => c.status },
    { key: 'requestedAt', header: 'Requested', type: 'date', sortable: false, cell: (c: Connection) => c.requestedAt },
    { key: 'decidedAt', header: 'Decided', type: 'date', sortable: false, cell: (c: Connection) => c.decidedAt ?? '' },
  ];

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.state = 'pending';
    this.cdr.markForCheck();
    this.service.list(this.pageIndex, this.pageSize).subscribe({
      next: (page) => {
        this.connections = page.content;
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

  onPage(event: PageEvent): void {
    this.pageIndex = event.pageIndex;
    this.pageSize = event.pageSize;
    this.load();
  }
}
