import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  OnInit,
  TemplateRef,
  ViewChild,
  inject,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';


import { StepUpDialogComponent } from '../../../shared/components/step-up/step-up-dialog.component';
import { DataTableComponent, TableColumn, PageHeaderComponent } from '@registerwerk/ui';
import { HolderBlockService, normalizeWalletAddress } from '../../../core/api/holder-block.service';
import { HolderBlock, HolderBlockFreeze, BlockType } from '../../../core/models';
import { AsyncSectionStatus } from '../../../core/async/async-section';
import { AuthService } from '../../../core/auth/auth.service';

const FREEZE_STATE: Record<HolderBlockFreeze['status'], string> = {
  SUBMITTED: 'Freeze sent, not yet confirmed',
  CONFIRMED: 'Frozen',
  FAILED: 'Freeze failed',
  UNSUPPORTED_ON_CHAIN: 'Not supported: freeze by hand',
  RELEASE_SUBMITTED: 'Release sent, not yet confirmed',
  RELEASED: 'Released',
  RELEASE_FAILED: 'Release failed',
};

/** "2 of 3 confirmed, 1 failed": what the register block has achieved on chain so far. */
export function freezeSummary(freezes: HolderBlockFreeze[]): string {
  if (!freezes.length) return 'No chain freeze';
  const count = (status: HolderBlockFreeze['status']) => freezes.filter(f => f.status === status).length;
  const parts = [`${count('CONFIRMED')} of ${freezes.length} confirmed`];
  if (count('FAILED')) parts.push(`${count('FAILED')} failed`);
  if (count('UNSUPPORTED_ON_CHAIN')) parts.push(`${count('UNSUPPORTED_ON_CHAIN')} not supported`);
  return parts.join(', ');
}

@Component({
  selector: 'app-holder-blocks',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    FormsModule,
    MatButtonModule,
    MatDialogModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatSelectModule,
    MatTooltipModule,
    DataTableComponent,
    PageHeaderComponent,
  ],
  template: `
    <app-page-header
      title="Holder Blocks (Sperrvermerk)"
      subtitle="§16 eWpG — Legal blocks on holder wallets. All creates and lifts require step-up authentication and dual control.">
      @if (canManage) {
        <button type="button" mat-raised-button color="warn" (click)="openCreateDialog()">
          <mat-icon>lock</mat-icon>
          Create Block
        </button>
      }
    </app-page-header>

    <rw-data-table
      [columns]="columns"
      [rows]="blocks"
      [state]="state"
      (retry)="load()"
      filterPlaceholder="Filter by wallet, entity, type…"
      emptyMessage="No active holder blocks."
      [actionsTemplate]="rowActions"
      [stickyActions]="true">
    </rw-data-table>

    <ng-template #rowActions let-block>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        @if (freezesOf(block.id).length) {
          <button type="button" mat-stroked-button (click)="openFreezes(block)">
            <mat-icon>link</mat-icon>
            Chain status
          </button>
        }
        @if (canManage) {
          <button type="button" mat-stroked-button color="warn"
                  (click)="liftBlock(block)"
                  matTooltip="Lift block — requires step-up + dual control">
            <mat-icon>lock_open</mat-icon>
            Lift
          </button>
        }
      </div>
    </ng-template>

    <ng-template #freezeDialog let-block>
      <h2 mat-dialog-title style="word-break:break-all">On-chain freeze of {{ block.walletAddress }}</h2>
      <mat-dialog-content>
        <p style="font-size:12px;color:var(--rw-text-secondary);margin-top:0">
          The register block applies whatever the chain says. These are the token deployments it has to reach.
        </p>
        <table style="width:100%;border-collapse:collapse;font-size:13px">
          <thead>
            <tr style="text-align:left;color:var(--rw-text-secondary)">
              <th style="padding:6px 12px 6px 0">Asset</th>
              <th style="padding:6px 12px 6px 0">Chain</th>
              <th style="padding:6px 12px 6px 0">State</th>
              <th style="padding:6px 0">Detail</th>
            </tr>
          </thead>
          <tbody>
            @for (f of freezesOf(block.id); track f.deploymentId + f.walletAddress) {
              <tr style="border-top:1px solid color-mix(in srgb, var(--rw-text-secondary) 25%, transparent)">
                <td style="padding:8px 12px 8px 0">{{ f.assetName ?? f.deploymentId }}</td>
                <td style="padding:8px 12px 8px 0">{{ f.chain }} {{ f.network }}</td>
                <td style="padding:8px 12px 8px 0">{{ stateLabel(f) }}</td>
                <td style="padding:8px 0;word-break:break-all">{{ f.detail ?? f.txHash }}</td>
              </tr>
            }
          </tbody>
        </table>
      </mat-dialog-content>
      <mat-dialog-actions style="justify-content:flex-end">
        <button type="button" mat-stroked-button mat-dialog-close>Close</button>
      </mat-dialog-actions>
    </ng-template>

    <!-- Create Block Dialog -->
    <ng-template #createDialog>
      <h2 mat-dialog-title>Create Holder Block (Sperrvermerk)</h2>
      <mat-dialog-content style="display:flex;flex-direction:column;gap:12px;min-width:460px;padding-top:8px">
        <div style="font-size:12px;color:var(--rw-text-secondary);padding:10px 12px;background:var(--rw-rejected-bg);border-radius:6px;border:1px solid color-mix(in srgb, var(--rw-rejected-fg) 30%, transparent)">
          This action requires <strong>step-up authentication and dual control (4-eyes)</strong>.
          The block will be confirmed in the next step.
        </div>
        <mat-form-field appearance="outline">
          <mat-label>Wallet address *</mat-label>
          <input matInput [(ngModel)]="createForm.walletAddress" placeholder="0x…" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Block type *</mat-label>
          <mat-select [(ngModel)]="createForm.blockType">
            @for (t of blockTypes; track t) {
              <mat-option [value]="t">{{ t.replace('_',' ') }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Legal basis *</mat-label>
          <input matInput [(ngModel)]="createForm.legalBasis"
                 placeholder="e.g. Court order Ref. XY, §16 eWpG" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Court reference (optional)</mat-label>
          <input matInput [(ngModel)]="createForm.courtRef" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Entity ID (optional)</mat-label>
          <input matInput [(ngModel)]="createForm.entityId" placeholder="UUID" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Asset ID (optional)</mat-label>
          <input matInput [(ngModel)]="createForm.assetId" placeholder="UUID" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Expires at (optional, ISO-8601)</mat-label>
          <input matInput [(ngModel)]="createForm.expiresAt" placeholder="2025-12-31T00:00:00Z" />
          <mat-hint>Must be in the future; a legal-order block with an expiry also needs a court reference. The second approver confirms the expiry date. A block never lifts by itself: after the date it stays in expiry review until a confirmed lift.</mat-hint>
        </mat-form-field>
      </mat-dialog-content>
      <mat-dialog-actions style="justify-content:flex-end;gap:8px">
        <button type="button" mat-stroked-button mat-dialog-close>Cancel</button>
        <button type="button" mat-raised-button color="warn"
                (click)="submitCreate()"
                [disabled]="!createForm.walletAddress || !createForm.blockType || !createForm.legalBasis">
          <mat-icon>lock</mat-icon>
          Create Block
        </button>
      </mat-dialog-actions>
    </ng-template>
  `,
})
export class HolderBlocksComponent implements OnInit {
  @ViewChild('createDialog') createDialogTpl!: TemplateRef<unknown>;
  @ViewChild('freezeDialog') freezeDialogTpl!: TemplateRef<unknown>;

  private readonly service = inject(HolderBlockService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly auth = inject(AuthService);

  readonly canManage = this.auth.hasRole('REGISTRY_ADMIN');

  blocks: HolderBlock[] = [];
  private freezes = new Map<string, HolderBlockFreeze[]>();
  private freezesFailed = false;
  state: AsyncSectionStatus = 'pending';

  readonly blockTypes: BlockType[] = [
    'PFANDRECHT', 'PFAENDUNG', 'GERICHTSBESCHLUSS', 'NACHLASSSPERRE',
    'VERFUGUNGSVERBOT', 'INSOLVENZ', 'TOD', 'REGULATORISCH',
  ];

  createForm: {
    walletAddress: string;
    blockType: BlockType | '';
    legalBasis: string;
    courtRef: string;
    entityId: string;
    assetId: string;
    expiresAt: string;
  } = { walletAddress: '', blockType: '', legalBasis: '', courtRef: '', entityId: '', assetId: '', expiresAt: '' };

  readonly columns: TableColumn[] = [
    {
      key: 'blockType',
      header: 'Block Type',
      cell: (b: HolderBlock) => b.blockType.replace('_', ' '),
      type: 'badge',
    },
    {
      key: 'walletAddress',
      header: 'Wallet Address',
      cell: (b: HolderBlock) => b.walletAddress,
      type: 'mono',
    },
    {
      key: 'onChain',
      header: 'On Chain',
      cell: (b: HolderBlock) => this.freezesFailed ? 'Unavailable' : freezeSummary(this.freezesOf(b.id)),
    },
    {
      key: 'entityId',
      header: 'Entity',
      cell: (b: HolderBlock) => b.entityId ?? '—',
      type: 'mono',
    },
    {
      key: 'legalBasis',
      header: 'Legal Basis',
      cell: (b: HolderBlock) => b.legalBasis,
    },
    {
      key: 'courtRef',
      header: 'Court Ref.',
      cell: (b: HolderBlock) => b.courtRef ?? '—',
    },
    {
      key: 'startsAt',
      header: 'Active Since',
      cell: (b: HolderBlock) => b.startsAt,
      type: 'date',
    },
    {
      key: 'status',
      header: 'Status',
      cell: (b: HolderBlock) => b.status === 'EXPIRY_REVIEW' ? 'Expired - awaiting confirmed lift' : b.status,
      type: 'badge',
    },
    {
      key: 'expiresAt',
      header: 'Expires',
      cell: (b: HolderBlock) => b.expiresAt,
      type: 'date',
    },
  ];

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.state = 'pending';
    this.cdr.markForCheck();

    this.service.listAllActive().subscribe({
      next: (blocks) => {
        this.blocks = blocks;
        this.state = 'ready';
        this.cdr.markForCheck();
        this.loadFreezes();
      },
      error: () => {
        this.state = 'error';
        this.cdr.markForCheck();
      },
    });
  }

  /** Separate from the list, so that the blocks still show if the chain state cannot be read. */
  private loadFreezes(): void {
    this.service.listFreezes().subscribe({
      next: (freezes) => {
        this.freezes = new Map();
        for (const f of freezes) this.freezes.set(f.holderBlockId, [...(this.freezes.get(f.holderBlockId) ?? []), f]);
        this.freezesFailed = false;
        this.blocks = [...this.blocks];
        this.cdr.markForCheck();
      },
      error: () => {
        this.freezesFailed = true;
        this.blocks = [...this.blocks];
        this.cdr.markForCheck();
      },
    });
  }

  freezesOf(blockId: string): HolderBlockFreeze[] {
    return this.freezes.get(blockId) ?? [];
  }

  stateLabel(freeze: HolderBlockFreeze): string {
    return FREEZE_STATE[freeze.status];
  }

  openFreezes(block: HolderBlock): void {
    this.dialog.open(this.freezeDialogTpl, { width: '820px', maxWidth: '92vw', data: block });
  }

  openCreateDialog(): void {
    this.createForm = { walletAddress: '', blockType: '', legalBasis: '', courtRef: '', entityId: '', assetId: '', expiresAt: '' };
    this.dialog.open(this.createDialogTpl, { width: '520px' });
  }

  submitCreate(): void {
    this.dialog.closeAll();

    // The approval covers exactly this body (the service normalises the wallet address the same way).
    const request = {
      walletAddress: this.createForm.walletAddress,
      blockType: this.createForm.blockType as BlockType,
      legalBasis: this.createForm.legalBasis,
      courtRef: this.createForm.courtRef || undefined,
      entityId: this.createForm.entityId || undefined,
      assetId: this.createForm.assetId || undefined,
      expiresAt: this.createForm.expiresAt || undefined,
    };
    const ref = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Create Sperrvermerk on wallet ${this.createForm.walletAddress} (§16 eWpG)`,
        action: 'SPERRVERMERK_CREATE',
        target: 'POST /api/v1/holder-blocks',
        targetBody: { ...request, walletAddress: normalizeWalletAddress(request.walletAddress) },
      },
      width: '500px',
      disableClose: true,
    });

    ref.afterClosed().subscribe((result) => {
      if (!result) return;

      this.service.create(request, result.stepUpToken, result.dualControlToken!).subscribe({
        next: (block) => {
          this.blocks = [block, ...this.blocks];
          this.cdr.markForCheck();
          this.snackBar.open('Holder block created. Audit event recorded.', 'Dismiss', { duration: 5000 });
        },
        error: (err) => this.snackBar.open(err?.error?.message ?? 'Failed to create block.', 'Dismiss', { duration: 6000 }),
      });
    });
  }

  liftBlock(block: HolderBlock): void {
    // The reason is part of what the approver binds, so it is asked for before the step-up dialog.
    const reason = prompt('Lift reason (required for audit trail):');
    if (!reason) return;

    const ref = this.dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Lift Sperrvermerk on wallet ${block.walletAddress} (§16 eWpG)`,
        action: 'SPERRVERMERK_LIFT',
        target: `POST /api/v1/holder-blocks/${block.id}/lift`,
        targetBody: { reason },
      },
      width: '500px',
      disableClose: true,
    });

    ref.afterClosed().subscribe((result) => {
      if (!result) return;

      this.service.lift(block.id, reason, result.stepUpToken, result.dualControlToken!).subscribe({
        next: () => {
          this.blocks = this.blocks.filter(b => b.id !== block.id);
          this.cdr.markForCheck();
          this.snackBar.open('Block lifted. Audit event recorded.', 'Dismiss', { duration: 5000 });
        },
        error: (err) => this.snackBar.open(err?.error?.message ?? 'Failed to lift block.', 'Dismiss', { duration: 6000 }),
      });
    });
  }
}
