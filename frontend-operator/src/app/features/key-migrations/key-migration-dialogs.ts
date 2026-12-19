import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef, MAT_DIALOG_DATA } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { EntityService } from '../../core/api/entity.service';
import { IdentityMethod, KeyMigrationRequest, LegalEntity } from '../../core/models';

export const IDENTITY_METHODS: { value: IdentityMethod; label: string }[] = [
  { value: 'IN_PERSON', label: 'In person with an identity document' },
  { value: 'VIDEO_IDENTIFICATION', label: 'Video identification' },
  { value: 'NOTARISED_DECLARATION', label: 'Notarised declaration' },
  { value: 'CALLBACK_TO_KNOWN_CONTACT', label: 'Call back to a known contact' },
  { value: 'OTHER', label: 'Other (describe in the evidence)' },
];

const DIALOG_STYLES = `
  p.note { color: var(--rw-text-muted); font-size: 13px; line-height: 1.6; }
  mat-form-field { width: 100%; }
`;

/** One required text: a reason, a finding. Closes with the trimmed text. */
@Component({
  selector: 'app-text-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule],
  styles: [DIALOG_STYLES],
  template: `
    <h2 mat-dialog-title>{{ data.title }}</h2>
    <mat-dialog-content>
      <p class="note">{{ data.note }}</p>
      <mat-form-field appearance="outline">
        <mat-label>{{ data.label }}</mat-label>
        <textarea matInput rows="3" maxlength="1000" [(ngModel)]="text"></textarea>
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!text.trim()" (click)="ref.close(text.trim())">Continue</button>
    </mat-dialog-actions>
  `,
})
export class TextDialogComponent {
  readonly ref = inject(MatDialogRef<TextDialogComponent>);
  readonly data: { title: string; note: string; label: string } = inject(MAT_DIALOG_DATA);
  text = '';
}

/** How the holder was identified, without relying on the old key. */
@Component({
  selector: 'app-identity-check-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatSelectModule],
  styles: [DIALOG_STYLES],
  template: `
    <h2 mat-dialog-title>Record the identity check</h2>
    <mat-dialog-content>
      <p class="note">
        A signature of the old key proves nothing here: that key may be the one that is broken or stolen. Identify the
        holder another way, and check that the new wallet address is really theirs.
      </p>
      <mat-form-field appearance="outline">
        <mat-label>Method</mat-label>
        <mat-select [(ngModel)]="method">
          @for (option of methods; track option.value) {
            <mat-option [value]="option.value">{{ option.label }}</mat-option>
          }
        </mat-select>
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>Where the evidence is filed</mat-label>
        <textarea matInput rows="3" maxlength="1000" [(ngModel)]="evidence"
                  placeholder="Case number, recording, document reference"></textarea>
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!method || !evidence.trim()" (click)="submit()">Continue</button>
    </mat-dialog-actions>
  `,
})
export class IdentityCheckDialogComponent {
  private readonly ref = inject(MatDialogRef<IdentityCheckDialogComponent>);
  readonly methods = IDENTITY_METHODS;
  method: IdentityMethod | '' = '';
  evidence = '';

  submit(): void {
    this.ref.close({ method: this.method, evidence: this.evidence.trim() });
  }
}

/** A transfer the operator made with the standard's own tools. */
@Component({
  selector: 'app-record-transfer-dialog',
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule],
  styles: [DIALOG_STYLES],
  template: `
    <h2 mat-dialog-title>Record a transfer</h2>
    <mat-dialog-content>
      <p class="note">
        Name the transaction that moved {{ data.asset }} from the old to the new wallet. It has to be indexed and final.
        Only on Solana and Stellar, where transfers between holders cannot be observed, may you instead state how you
        checked it.
      </p>
      <mat-form-field appearance="outline">
        <mat-label>Transaction hash or signature</mat-label>
        <input matInput maxlength="128" [(ngModel)]="txHash">
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>How it was checked (Solana, Stellar)</mat-label>
        <textarea matInput rows="2" maxlength="1000" [(ngModel)]="statement"></textarea>
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!txHash.trim() && !statement.trim()" (click)="submit()">Continue</button>
    </mat-dialog-actions>
  `,
})
export class RecordTransferDialogComponent {
  private readonly ref = inject(MatDialogRef<RecordTransferDialogComponent>);
  readonly data: { asset: string } = inject(MAT_DIALOG_DATA);
  txHash = '';
  statement = '';

  submit(): void {
    this.ref.close({ txHash: this.txHash.trim() || undefined, statement: this.statement.trim() || undefined });
  }
}

/** Files a migration for a holder who cannot file it in the customer portal. */
@Component({
  selector: 'app-key-migration-request-dialog',
  standalone: true,
  imports: [
    FormsModule, MatAutocompleteModule, MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule,
  ],
  styles: [DIALOG_STYLES],
  template: `
    <h2 mat-dialog-title>New key migration</h2>
    <mat-dialog-content>
      <p class="note">
        Holders can file this themselves in the customer portal, signing with the new wallet. Nothing moves until the
        identity check is recorded and two operators approve.
      </p>
      <mat-form-field appearance="outline">
        <mat-label>Holder</mat-label>
        <input matInput [ngModel]="search()" (ngModelChange)="find($event)" [matAutocomplete]="holders"
               placeholder="Type a name">
        <mat-autocomplete #holders="matAutocomplete" (optionSelected)="choose($event.option.value)"
                          [displayWith]="label">
          @for (entity of options(); track entity.id) {
            <mat-option [value]="entity">{{ entity.currentName }} ({{ entity.entityNumber }})</mat-option>
          }
        </mat-autocomplete>
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>Old wallet address</mat-label>
        <input matInput maxlength="255" [(ngModel)]="oldWallet">
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>New wallet address</mat-label>
        <input matInput maxlength="255" [(ngModel)]="newWallet">
      </mat-form-field>
      <mat-form-field appearance="outline">
        <mat-label>Reason</mat-label>
        <textarea matInput rows="2" maxlength="1000" [(ngModel)]="reason"
                  placeholder="Key lost, stolen, or its signature scheme no longer trusted"></textarea>
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button mat-dialog-close>Cancel</button>
      <button type="button" mat-flat-button [disabled]="!valid" (click)="submit()">File request</button>
    </mat-dialog-actions>
  `,
})
export class KeyMigrationRequestDialogComponent {
  private readonly ref = inject(MatDialogRef<KeyMigrationRequestDialogComponent>);
  private readonly entities = inject(EntityService);

  readonly search = signal<string | LegalEntity>('');
  readonly options = signal<LegalEntity[]>([]);
  holder: LegalEntity | null = null;
  oldWallet = '';
  newWallet = '';
  reason = '';
  private latest = '';

  readonly label = (entity: LegalEntity | string | null): string =>
    !entity ? '' : typeof entity === 'string' ? entity : entity.currentName;

  get valid(): boolean {
    return !!this.holder && !!this.oldWallet.trim() && !!this.newWallet.trim() && !!this.reason.trim();
  }

  find(value: string | LegalEntity): void {
    this.search.set(value);
    if (typeof value !== 'string') return;
    this.holder = null;
    this.latest = value.trim();
    if (this.latest.length < 2) {
      this.options.set([]);
      return;
    }
    const asked = this.latest;
    this.entities.getEntities({ search: asked, size: 10 }).subscribe(page => {
      // Answers can overtake each other while typing.
      if (asked === this.latest) this.options.set(page.content);
    });
  }

  choose(entity: LegalEntity): void {
    this.holder = entity;
  }

  submit(): void {
    const request: KeyMigrationRequest = {
      legalEntityId: this.holder!.id,
      oldWalletAddress: this.oldWallet.trim(),
      newWalletAddress: this.newWallet.trim(),
      reason: this.reason.trim(),
    };
    this.ref.close(request);
  }
}
