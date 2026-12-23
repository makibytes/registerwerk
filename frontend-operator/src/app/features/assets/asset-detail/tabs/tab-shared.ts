import { MatDialog } from '@angular/material/dialog';
import { StepUpDialogComponent, StepUpDialogResult } from '../../../../shared/components/step-up/step-up-dialog.component';
import { AddressPickerDialogComponent, AddressPickerDialogData } from '../../../../shared/components/address-picker-dialog.component';
import { DualControlTokens } from '../../../../core/api/dual-control-headers';

/** Styles the tabs of the asset screen have in common. */
export const TAB_STYLES = `
  :host { display: block; }
  .tab-content { padding-top: 20px; }
  table { width: 100%; }
  .spinner-wrap { display: flex; justify-content: center; padding: 40px; }
  .field-grid {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 8px 24px;
    @media (max-width: 600px) { grid-template-columns: 1fr; }
  }
  .field-item {
    padding: 12px 0;
    border-bottom: 1px solid var(--rw-border);
    .field-label {
      font-size: 12px;
      color: var(--rw-text-muted);
      text-transform: uppercase;
      letter-spacing: 0.5px;
      margin-bottom: 4px;
    }
    .field-value { font-size: 14px; color: var(--rw-text-primary); }
  }
  .mint-form {
    max-width: 480px;
    display: flex;
    flex-direction: column;
    gap: 12px;
    margin-bottom: 24px;
    .form-row {
      display: flex;
      gap: 12px;
      align-items: flex-start;
      mat-form-field { flex: 1; }
    }
  }
`;

/** Opens the step-up dialog for a 4-eyes action and runs `run` with both tokens. */
export function withDualControl(dialog: MatDialog, action: string, reason: string,
                                run: (tokens: DualControlTokens) => void, target?: string, targetBody?: unknown): void {
  dialog.open(StepUpDialogComponent, {
    data: { requireDualControl: true, reason, action, target, targetBody },
    width: '500px',
    disableClose: true,
  }).afterClosed().subscribe((result: StepUpDialogResult | undefined) => {
    if (result?.stepUpToken && result.dualControlToken) {
      run({ stepUpToken: result.stepUpToken, dualControlToken: result.dualControlToken });
    }
  });
}

export function pickAddress(dialog: MatDialog, mode: 'WALLET' | 'CONTRACT' | 'ANY', title: string,
                            callback: (address: string) => void): void {
  dialog.open<AddressPickerDialogComponent, AddressPickerDialogData, string>(
    AddressPickerDialogComponent,
    { data: { mode, title }, width: '560px' },
  ).afterClosed().subscribe((address) => { if (address) callback(address); });
}

/** Short address form; the register holder's investor id is not resolvable client-side. */
export function shortAddress(address: string): string {
  return address.length > 14 ? `${address.slice(0, 8)}…${address.slice(-6)}` : address;
}

export function isWholeAmount(value: string | null): boolean {
  return /^[1-9]\d*$/.test((value ?? '').trim());
}

export function errorText(error: { error?: { message?: string } }, fallback: string): string {
  return error?.error?.message ?? fallback;
}
