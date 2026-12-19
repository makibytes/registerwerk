import { Component, input } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';
import { AlgorithmState } from '../../core/models';

/**
 * An algorithm id with what the crypto policy currently says about it. A deprecated or broken algorithm is flagged
 * where the key is listed, so an operator sees which wallets an algorithm break touches.
 */
@Component({
  selector: 'app-algorithm-badge',
  standalone: true,
  imports: [MatIconModule, MatTooltipModule],
  styles: [`
    .algo { display: inline-flex; align-items: center; gap: 4px; padding: 2px 8px; border-radius: 4px; font-size: 11px;
      font-weight: 600; font-family: 'IBM Plex Mono', monospace; background: var(--rw-bg); color: var(--rw-text-primary);
      border: 1px solid var(--rw-border); white-space: nowrap; }
    .algo.recommended, .algo.accepted { background: var(--rw-approved-bg); color: var(--rw-approved-fg); border-color: transparent; }
    .algo.deprecated { background: var(--rw-pending-bg); color: var(--rw-pending-fg); border-color: transparent; }
    .algo.broken { background: var(--rw-rejected-bg); color: var(--rw-rejected-fg); border-color: transparent; }
    mat-icon { font-size: 13px; width: 13px; height: 13px; }
  `],
  template: `
    <span class="algo" [class.recommended]="state() === 'RECOMMENDED'" [class.accepted]="state() === 'ACCEPTED'"
          [class.deprecated]="state() === 'DEPRECATED'" [class.broken]="state() === 'BROKEN'"
          [matTooltip]="tooltip()">
      @if (state() === 'BROKEN') { <mat-icon aria-hidden="true">error</mat-icon> }
      @else if (state() === 'DEPRECATED') { <mat-icon aria-hidden="true">warning</mat-icon> }
      @else if (quantumResistant()) { <mat-icon aria-hidden="true">shield</mat-icon> }
      {{ keyType() }}
      <span class="visually-hidden" style="position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0 0 0 0)">
        {{ state() ? ', ' + state()!.toLowerCase() : '' }}{{ quantumResistant() ? ', quantum-resistant' : '' }}
      </span>
    </span>
  `,
})
export class AlgorithmBadgeComponent {
  readonly keyType = input.required<string>();
  readonly state = input<AlgorithmState | null>(null);
  readonly quantumResistant = input(false);

  tooltip(): string {
    const state = this.state();
    const policy = state ? `Crypto policy: ${state.toLowerCase()}` : 'Not in the crypto registry';
    return this.quantumResistant() ? `${policy}. Quantum-resistant algorithm.` : policy;
  }
}
