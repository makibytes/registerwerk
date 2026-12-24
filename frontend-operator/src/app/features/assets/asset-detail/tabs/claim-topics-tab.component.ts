import { ChangeDetectorRef, Component, Input, OnChanges, SimpleChanges, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { Erc3643Service, ClaimTopic } from '../../../../core/api/erc3643.service';
import { AddClaimTopicDialogComponent, AddClaimTopicData } from '../add-claim-topic-dialog.component';
import { TAB_STYLES, errorText } from './tab-shared';

@Component({
  selector: 'app-claim-topics-tab',
  standalone: true,
  imports: [
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTableModule,
  ],
  styles: [TAB_STYLES],
  template: `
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
  `,
})
export class ClaimTopicsTabComponent implements OnChanges {
  @Input({ required: true }) assetId!: string;
  /** The deployment the actions go to. */
  @Input() deploymentId: string | null = null;
  /** The confirmed deployment whose topics are listed; null when there is none. */
  @Input() suiteDeploymentId: string | null = null;
  @Input() canMutate = false;

  private readonly erc3643Service = inject(Erc3643Service);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  topicsLoading = false;
  claimTopics: ClaimTopic[] = [];

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['suiteDeploymentId'] && this.suiteDeploymentId) this.loadClaimTopics(this.suiteDeploymentId);
  }

  private loadClaimTopics(deploymentId: string): void {
    this.topicsLoading = true;
    this.erc3643Service.getClaimTopics(this.assetId, deploymentId).subscribe({
      next: (topics) => { this.claimTopics = topics ?? []; this.topicsLoading = false; this.cdr.markForCheck(); },
      error: () => { this.topicsLoading = false; this.cdr.markForCheck(); },
    });
  }

  openAddClaimTopicDialog(): void {
    const depId = this.deploymentId;
    if (!depId) return;
    this.dialog.open(AddClaimTopicDialogComponent, { width: '360px' })
      .afterClosed()
      .subscribe((data: AddClaimTopicData | undefined) => {
        if (!data) return;
        this.erc3643Service.addClaimTopic(this.assetId, depId, data).subscribe({
          next: () => {
            this.loadClaimTopics(depId);
            this.snackBar.open('Claim topic added.', 'OK', { duration: 2000 });
          },
          error: (err) => this.snackBar.open(errorText(err, 'Failed to add claim topic.'), 'Dismiss', { duration: 5000 }),
        });
      });
  }
}
