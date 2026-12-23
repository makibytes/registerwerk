import { ChangeDetectorRef, Component, Input, OnInit, inject } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { downloadBlob } from '@registerwerk/ui';
import { AssetService } from '../../../../core/api/asset.service';
import { Asset, AssetDeployment, AssetDocument } from '../../../../core/models';
import { TAB_STYLES, errorText, withDualControl } from './tab-shared';

@Component({
  selector: 'app-term-sheet-tab',
  standalone: true,
  imports: [
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTableModule,
    MatTooltipModule,
    DatePipe,
    DecimalPipe,
  ],
  styles: [TAB_STYLES, `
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
  `,
})
export class TermSheetTabComponent implements OnInit {
  @Input({ required: true }) asset!: Asset;
  @Input() deployments: AssetDeployment[] = [];
  @Input() canMutate = false;

  private readonly assetService = inject(AssetService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  tsLoading = false;
  tsUploading = false;
  tsSyncing = false;
  termSheetDocs: AssetDocument[] = [];
  readonly termSheetColumns = ['type', 'source', 'fileName', 'mimeType', 'sizeBytes', 'uploadedAt', 'actions'];

  ngOnInit(): void {
    this.loadTermSheetDocs();
  }

  loadTermSheetDocs(): void {
    this.tsLoading = true;
    this.assetService.listDocuments(this.asset.id).subscribe({
      next: docs => { this.termSheetDocs = docs; this.tsLoading = false; this.cdr.markForCheck(); },
      error: () => { this.tsLoading = false; this.cdr.markForCheck(); },
    });
  }

  onTermSheetFileSelected(event: Event): void {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (!file) return;
    this.tsUploading = true;
    // On an issued asset the public term sheet can only be replaced by an approved amendment.
    const issued = ['ISSUED', 'SUSPENDED', 'REDEMPTION_PENDING', 'REDEEMED'].includes(this.asset.status);
    if (issued) {
      this.tsUploading = false;
      withDualControl(this.dialog, 'TERM_SHEET_AMENDMENT', `Amend the term sheet of ${this.asset.name}`, (tokens) => {
        this.tsUploading = true;
        this.cdr.markForCheck();
        this.assetService.amendTermSheet(this.asset.id, file, tokens).subscribe({
          next: () => {
            this.tsUploading = false;
            this.cdr.markForCheck();
            this.snackBar.open('Term sheet amended; the previous version is kept as superseded.', 'OK', { duration: 5000 });
            this.loadTermSheetDocs();
          },
          error: (err) => {
            this.tsUploading = false;
            this.cdr.markForCheck();
            this.snackBar.open(errorText(err, 'The amendment was refused.'), 'Close', { duration: 6000 });
          },
        });
      }, `POST /api/v1/assets/${this.asset.id}/documents/term-sheet-amendment`);
      return;
    }
    this.assetService.uploadDocument(this.asset.id, file).subscribe({
      next: doc => {
        this.termSheetDocs = [doc, ...this.termSheetDocs];
        this.tsUploading = false;
        this.asset.hasTermSheet = true;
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
    const depId = this.deployments[0]?.id;
    if (!depId) return;
    this.tsSyncing = true;
    this.assetService.syncFromChain(this.asset.id, depId).subscribe({
      next: doc => {
        this.termSheetDocs = [doc, ...this.termSheetDocs];
        this.tsSyncing = false;
        this.asset.hasTermSheet = true;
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
    this.assetService.downloadDocument(this.asset.id, doc.id).subscribe({
      next: (blob) => downloadBlob(blob, doc.fileName ?? 'term_sheet'),
      error: (err) => this.snackBar.open(errorText(err, 'Failed to download term sheet.'), 'Dismiss', { duration: 5000 }),
    });
  }

  deleteTermSheet(doc: AssetDocument): void {
    if (!confirm('Delete this document?')) return;
    this.assetService.deleteDocument(this.asset.id, doc.id).subscribe({
      next: () => {
        this.termSheetDocs = this.termSheetDocs.filter(d => d.id !== doc.id);
        if (this.termSheetDocs.length === 0) this.asset.hasTermSheet = false;
        this.cdr.markForCheck();
        this.snackBar.open('Document deleted.', 'OK', { duration: 2000 });
      },
      error: (err) => this.snackBar.open(errorText(err, 'Failed to delete document.'), 'Dismiss', { duration: 5000 }),
    });
  }
}
