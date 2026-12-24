import { ChangeDetectorRef, Component, EventEmitter, Input, OnChanges, Output, SimpleChanges, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatDividerModule } from '@angular/material/divider';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { AssetService } from '../../../../core/api/asset.service';
import { MintControlService, MintControlRule, RuleType } from '../../../../core/api/mint-control.service';
import { SlotService } from '../../../../core/api/slot.service';
import { TransactionService } from '../../../../core/api/transaction.service';
import { Asset, AssetHolder } from '../../../../core/models';
import { AddressComponent } from '../../../../shared/components/address.component';
import { TAB_STYLES, errorText, isWholeAmount, pickAddress, shortAddress, withDualControl } from './tab-shared';

@Component({
  selector: 'app-mint-control-tab',
  standalone: true,
  imports: [
    FormsModule,
    MatButtonModule,
    MatDividerModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressSpinnerModule,
    MatSelectModule,
    MatTableModule,
    MatTooltipModule,
    AddressComponent,
    DatePipe,
  ],
  styles: [TAB_STYLES],
  template: `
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
          <button type="button" mat-raised-button color="primary" (click)="mintTokens()" [disabled]="!deploymentId || !mintAddress || !isWholeAmount(mintAmount)">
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
          <button type="button" mat-raised-button color="warn" (click)="burnTokens()" [disabled]="!deploymentId || !burnAddress || !isWholeAmount(burnAmount)">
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
                    [disabled]="!deploymentId || !whitelistAddress">
              <mat-icon>how_to_reg</mat-icon>
              Whitelist
            </button>
            <button type="button" mat-stroked-button color="warn" (click)="setWhitelisted(false)"
                    [disabled]="!deploymentId || !whitelistAddress">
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
  `,
})
export class MintControlTabComponent implements OnChanges {
  @Input({ required: true }) asset!: Asset;
  /** The deployment the actions go to; null until one exists. */
  @Input() deploymentId: string | null = null;
  @Input() holders: AssetHolder[] = [];
  /** Tokens were minted or burned: the register rows changed. */
  @Output() readonly holdersChanged = new EventEmitter<void>();

  private readonly assetService = inject(AssetService);
  private readonly mintControlService = inject(MintControlService);
  private readonly slotService = inject(SlotService);
  private readonly txService = inject(TransactionService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly cdr = inject(ChangeDetectorRef);

  mintAddress = '';
  /** Decimal STRING (a JS number loses precision above 2^53 - P4B-7). */
  mintAmount: string | null = null;
  burnAddress = '';
  burnAmount: string | null = null;
  whitelistAddress = '';

  rulesLoading = false;
  mintRules: MintControlRule[] = [];
  readonly ruleColumns = ['target', 'type', 'maxAmount', 'created', 'actions'];

  readonly isWholeAmount = isWholeAmount;

  get isSolanaSplStandard(): boolean {
    return this.asset.tokenStandard.startsWith('SPL');
  }

  /** Tokens with a holder whitelist the registry can change: the ERC-20/721/1155 and vault family, and ERC-3525. */
  get canWhitelistHolders(): boolean {
    switch (this.asset.tokenStandard) {
      case 'ERC20': case 'ERC721': case 'ERC1155': case 'ERC4626': case 'ERC7540': case 'ERC3525': return true;
      default: return false;
    }
  }

  /** Register holders (wallet) selectable as mint recipients; `holders` carries the register rows. */
  get mintRecipients(): { walletAddress: string }[] {
    return this.holders
      .map(h => ({ walletAddress: h.address }))
      .filter(h => !!h.walletAddress);
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['deploymentId'] && this.deploymentId && !this.isSolanaSplStandard) {
      this.loadMintRules(this.deploymentId);
    }
  }

  loadMintRules(deploymentId: string): void {
    this.rulesLoading = true;
    this.mintControlService.listRules(this.asset.id, deploymentId).subscribe({
      next: (rules) => { this.mintRules = rules; this.rulesLoading = false; this.cdr.markForCheck(); },
      error: () => { this.rulesLoading = false; this.cdr.markForCheck(); },
    });
  }

  openAddRuleDialog(): void {
    const depId = this.deploymentId;
    if (!depId) return;
    pickAddress(this.dialog, 'ANY', 'Select target address for rule', (address) => {
      const typeInput = prompt('Rule type: MINT_ALLOWANCE, AUTO_APPROVE_TRANSFER, or AUTO_APPROVE_BURN');
      const ruleType = typeInput as RuleType;
      if (!['MINT_ALLOWANCE', 'AUTO_APPROVE_TRANSFER', 'AUTO_APPROVE_BURN'].includes(ruleType)) {
        this.snackBar.open('Invalid rule type.', 'OK', { duration: 3000 });
        return;
      }
      const maxAmountStr = prompt('Max amount (leave empty for unlimited):');
      this.mintControlService.createRule(this.asset.id, depId, {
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
    const depId = this.deploymentId;
    if (!depId || !confirm(`Deactivate rule for ${rule.targetAddress}?`)) return;
    this.mintControlService.deleteRule(this.asset.id, depId, rule.id).subscribe({
      next: () => {
        this.mintRules = this.mintRules.filter(r => r.id !== rule.id);
        this.cdr.markForCheck();
        this.snackBar.open('Rule deactivated.', 'OK', { duration: 2000 });
      },
      error: (err) => this.showActionError('Failed to deactivate rule.', err),
    });
  }

  pickAddress(mode: 'WALLET' | 'CONTRACT' | 'ANY', title: string, callback: (address: string) => void): void {
    pickAddress(this.dialog, mode, title, (address) => { callback(address); this.cdr.markForCheck(); });
  }

  setWhitelisted(whitelisted: boolean): void {
    const depId = this.deploymentId;
    const address = this.whitelistAddress;
    if (!depId || !address) return;
    const verb = whitelisted ? 'Whitelist' : 'Remove from the whitelist';
    const erc3525 = this.asset.tokenStandard === 'ERC3525';
    const path = erc3525
      ? `/api/v1/deployments/${depId}/holders/${whitelisted ? 'whitelist' : 'unwhitelist'}`
      : `/api/v1/assets/${this.asset.id}/deployments/${depId}/admin/${whitelisted ? 'whitelist' : 'unwhitelist'}`;
    withDualControl(this.dialog, 'WHITELIST_CHANGE', `${verb}: ${shortAddress(address)}`, (tokens) => {
      const call = erc3525
        ? this.slotService.setHolderWhitelisted(depId, address, whitelisted, tokens)
        : this.assetService.setWhitelisted(this.asset.id, depId, address, whitelisted, tokens);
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

  mintTokens(): void {
    const depId = this.deploymentId;
    if (!depId || !this.mintAddress || !isWholeAmount(this.mintAmount)) return;
    const body = { toAddress: this.mintAddress, amount: this.mintAmount!.trim() };
    // P4C-2: mint needs step-up + a second approver, and the recipient must be a registered holder.
    withDualControl(this.dialog, 'ISSUER_MINT', `Mint ${body.amount} tokens to ${shortAddress(body.toAddress)}`, (tokens) =>
      this.assetService.mint(this.asset.id, depId, body, tokens).subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Mint');
          this.snackBar.open(`Mint submitted to ${r.destinationHolder ?? body.toAddress}`, 'OK', { duration: 5000 });
          this.mintAddress = '';
          this.mintAmount = null;
          this.cdr.markForCheck();
          this.holdersChanged.emit();
        },
        error: (err) => this.showActionError('Mint failed.', err),
      }), `POST /api/v1/assets/${this.asset.id}/deployments/${depId}/issuer/mint`, body);
  }

  burnTokens(): void {
    const depId = this.deploymentId;
    if (!depId || !this.burnAddress || !isWholeAmount(this.burnAmount)) return;
    const body = { fromAddress: this.burnAddress, amount: this.burnAmount!.trim() };
    // T3-01: burning from any address is a §26 Einziehung — step-up + second approver.
    withDualControl(this.dialog, 'ISSUER_BURN_EWG26', 'Burn tokens', (tokens) =>
      this.assetService.burn(this.asset.id, depId, body, tokens).subscribe({
        next: (r) => {
          this.txService.track(r.txId, 'Burn');
          this.burnAddress = '';
          this.burnAmount = null;
          this.cdr.markForCheck();
          this.holdersChanged.emit();
        },
        error: (err) => this.showActionError('Burn failed.', err),
      }), `POST /api/v1/assets/${this.asset.id}/deployments/${depId}/issuer/burn`, body);
  }

  private showActionError(fallback: string, error: { error?: { message?: string } }): void {
    this.snackBar.open(errorText(error, fallback), 'Dismiss', { duration: 5000 });
  }
}
