import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatTableModule } from '@angular/material/table';
import {
  OwnRegisterStatement,
  RegisterStatementService,
  STATEMENT_OCCASIONS,
} from '../../core/api/register-statement.service';

@Component({
  selector: 'app-statements',
  standalone: true,
  imports: [
    CommonModule, RouterLink, MatButtonModule, MatCardModule, MatIconModule, MatPaginatorModule,
    MatProgressSpinnerModule, MatTableModule,
  ],
  template: `
    <div class="page-container">
      <div class="page-header"><h1>Register Statements</h1></div>
      <p class="hint">
        The statements the register issued about your company's individual entries (§ 19 eWpG). The list keeps what was
        said then; a current statement can be downloaded on the investment's page.
        <a routerLink="/verify-statement">Check a statement you received</a>.
      </p>

      @if (loading) {
        <div class="loading-overlay"><mat-spinner diameter="48"></mat-spinner></div>
      } @else if (loadError) {
        <div class="content-card load-error" role="alert">
          <mat-icon>error_outline</mat-icon>
          <span>Statements could not be loaded.</span>
          <button mat-stroked-button type="button" (click)="load()">Retry</button>
        </div>
      } @else {
        <mat-card class="table-card">
          <table mat-table [dataSource]="statements" class="mat-elevation-z0">
            <ng-container matColumnDef="issuedAt">
              <th mat-header-cell *matHeaderCellDef>Issued</th>
              <td mat-cell *matCellDef="let s">{{ s.issuedAt | date:'mediumDate' }}</td>
            </ng-container>
            <ng-container matColumnDef="asset">
              <th mat-header-cell *matHeaderCellDef>Asset</th>
              <td mat-cell *matCellDef="let s">
                <a [routerLink]="['/investments', s.assetId]">{{ s.assetName ?? s.assetId }}</a>
              </td>
            </ng-container>
            <ng-container matColumnDef="occasion">
              <th mat-header-cell *matHeaderCellDef>Occasion</th>
              <td mat-cell *matCellDef="let s">{{ occasion(s) }}</td>
            </ng-container>
            <ng-container matColumnDef="units">
              <th mat-header-cell *matHeaderCellDef>Units</th>
              <td mat-cell *matCellDef="let s">{{ s.nominalAmount | number }}</td>
            </ng-container>
            <ng-container matColumnDef="number">
              <th mat-header-cell *matHeaderCellDef>Verification number</th>
              <td mat-cell *matCellDef="let s"><code>{{ s.id }}</code></td>
            </ng-container>
            <ng-container matColumnDef="check">
              <th mat-header-cell *matHeaderCellDef></th>
              <td mat-cell *matCellDef="let s">
                <a mat-button routerLink="/verify-statement"
                   [queryParams]="{ id: s.id, digest: s.contentDigest }">Check</a>
              </td>
            </ng-container>
            <tr mat-header-row *matHeaderRowDef="columns"></tr>
            <tr mat-row *matRowDef="let row; columns: columns;"></tr>
            <tr class="mat-row" *matNoDataRow>
              <td class="mat-cell empty-row" [attr.colspan]="columns.length">
                No statements have been issued to your company yet.
              </td>
            </tr>
          </table>
          @if (total > pageSize) {
            <mat-paginator [length]="total" [pageIndex]="pageIndex" [pageSize]="pageSize" (page)="onPage($event)">
            </mat-paginator>
          }
        </mat-card>
      }
    </div>
  `,
  styles: [`
    .hint { font-size: 13px; color: var(--rw-text-secondary); max-width: 720px; margin: 0 0 16px; }
    .table-card { overflow-x: auto; }
    .table-card table { min-width: 820px; }
    code { font-size: 12px; }
    .hint a, td a:not([mat-button]) { color: var(--rw-accent); }
    .empty-row { text-align: center; padding: 32px; color: var(--rw-text-muted); }
    .load-error { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 10px; padding-block: 40px; color: var(--rw-text-secondary); }
    .load-error mat-icon { color: var(--rw-text-danger); }
  `],
})
export class StatementsComponent implements OnInit {
  private readonly service = inject(RegisterStatementService);
  private readonly cdr = inject(ChangeDetectorRef);

  statements: OwnRegisterStatement[] = [];
  loading = true;
  loadError = false;
  pageIndex = 0;
  readonly pageSize = 20;
  total = 0;
  readonly columns = ['issuedAt', 'asset', 'occasion', 'units', 'number', 'check'];

  ngOnInit(): void {
    this.load();
  }

  occasion(statement: OwnRegisterStatement): string {
    return STATEMENT_OCCASIONS[statement.trigger] ?? statement.trigger;
  }

  load(): void {
    this.loading = true;
    this.loadError = false;
    this.service.own(this.pageIndex, this.pageSize).subscribe({
      next: (page) => {
        this.statements = page.content;
        this.total = page.totalElements;
        this.loading = false;
        this.cdr.markForCheck();
      },
      error: () => {
        this.loading = false;
        this.loadError = true;
        this.cdr.markForCheck();
      },
    });
  }

  onPage(event: PageEvent): void {
    this.pageIndex = event.pageIndex;
    this.load();
  }
}
