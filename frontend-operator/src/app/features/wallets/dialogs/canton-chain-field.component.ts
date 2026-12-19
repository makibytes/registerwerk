import { Component, OnInit, inject, model, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { ChainService } from '../../../core/api/chain.service';
import { ChainConfig } from '../../../core/models';

/**
 * The Canton chain whose participant hosts the party. Shown only when more than one is enabled; with
 * exactly one the backend picks it.
 */
@Component({
  selector: 'app-canton-chain-field',
  standalone: true,
  imports: [FormsModule, MatFormFieldModule, MatSelectModule],
  styles: [`mat-form-field { width: 100%; } .note { font-size: 13px; color: var(--rw-text-danger); }`],
  template: `
    @if (chains().length > 1) {
      <mat-form-field appearance="outline">
        <mat-label>Canton chain</mat-label>
        <mat-select [ngModel]="chainConfigId()" (ngModelChange)="chainConfigId.set($event)">
          @for (chain of chains(); track chain.id) {
            <mat-option [value]="chain.id">{{ chain.displayName }}</mat-option>
          }
        </mat-select>
      </mat-form-field>
    } @else if (loaded() && chains().length === 0) {
      <p class="note" role="alert">No Canton chain is enabled. Enable one under Network Nodes first.</p>
    }
  `,
})
export class CantonChainFieldComponent implements OnInit {
  readonly chainConfigId = model<string | undefined>(undefined);
  readonly chains = signal<ChainConfig[]>([]);
  readonly loaded = signal(false);
  private readonly chainService = inject(ChainService);

  ngOnInit(): void {
    // On a failed load nothing is shown; the backend then picks the single chain or asks for one.
    this.chainService.listChains().subscribe(all => {
      this.chains.set(all.filter(c => c.chainType === 'CANTON' && c.enabled));
      this.loaded.set(true);
    });
  }
}
