import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, Input } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';
import type { CryptoStatus } from './crypto-status';

/**
 * The emergency banner of both portals. It renders nothing unless an algorithm is declared BROKEN. Staff get the
 * affected chains and open break-glass windows (the API sends them nothing else); customers get what to do.
 * Project a link into it for the portal's own details page.
 */
@Component({
  selector: 'rw-crypto-alarm-banner',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, MatIconModule],
  styles: [`
    :host { display: block; }
    .crypto-alarm {
      display: flex;
      align-items: flex-start;
      gap: 12px;
      padding: 10px 20px;
      background: var(--rw-rejected-bg);
      color: var(--rw-rejected-fg);
      border-bottom: 1px solid currentColor;
      font-size: 13px;
      line-height: 1.5;
    }
    mat-icon { flex-shrink: 0; }
    .crypto-alarm-text { min-width: 0; overflow-wrap: anywhere; }
    .crypto-alarm-text p { margin: 0; }
  `],
  template: `
    @if (status?.level === 'BROKEN') {
      <div class="crypto-alarm" role="alert">
        <mat-icon aria-hidden="true">gpp_maybe</mat-icon>
        <div class="crypto-alarm-text">
          <p>
            <strong>Signature algorithm declared broken: {{ status!.brokenAlgorithms.join(', ') }}.</strong>
            On-chain operations signed with it are refused.
          </p>
          @if (chains().length) {
            <p>Affected chains: {{ chains().join(', ') }}.</p>
          }
          @for (window of status!.breakGlass; track window.algorithm) {
            <p>
              Break-glass window open until {{ window.expiresAt | date: 'medium' }}: {{ window.algorithm }} can sign
              ({{ window.reason }}).
            </p>
          }
          @if (!chains().length && !status!.breakGlass.length) {
            <p>Ask your registry operator before acting on on-chain balances.</p>
          }
          <ng-content />
        </div>
      </div>
    }
  `,
})
export class CryptoAlarmBannerComponent {
  @Input() status: CryptoStatus | null | undefined;

  /** Each affected chain once, however many account models it has. */
  chains(): string[] {
    return [...new Set((this.status?.blockedChains ?? []).map(c => c.chainDisplayName))];
  }
}
