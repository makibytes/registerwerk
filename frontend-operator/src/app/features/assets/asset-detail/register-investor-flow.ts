import { MatDialog } from '@angular/material/dialog';
import { Observable, filter, map, switchMap } from 'rxjs';
import { Erc3643Service } from '../../../core/api/erc3643.service';
import { StepUpDialogComponent, StepUpDialogResult } from '../../../shared/components/step-up/step-up-dialog.component';
import {
  RegisterInvestorData, RegisterInvestorDialogComponent, RegisterInvestorPrefill,
} from './register-investor-dialog.component';

/**
 * Registers an investor in a token's identity registry: the registration dialog (with what is already known filled
 * in), then the second-factor and second-approver dialog, then the call. Completes without a value when either dialog
 * is cancelled.
 */
export function registerInvestorWithApproval(
  dialog: MatDialog,
  erc3643: Erc3643Service,
  target: { assetId: string; deploymentId: string; investor: string },
  prefill: RegisterInvestorPrefill,
): Observable<void> {
  const path = `/api/v1/assets/${target.assetId}/erc3643/${target.deploymentId}/identity-registry`;
  return dialog.open<RegisterInvestorDialogComponent, RegisterInvestorPrefill, RegisterInvestorData>(
    RegisterInvestorDialogComponent, { width: '440px', data: prefill },
  ).afterClosed().pipe(
    filter((body): body is RegisterInvestorData => !!body),
    switchMap((body) => dialog.open(StepUpDialogComponent, {
      data: {
        requireDualControl: true,
        reason: `Register a wallet for ${target.investor}`,
        action: 'IDENTITY_REGISTRATION',
        target: `POST ${path}`,
        targetBody: body,
      },
      width: '500px',
      disableClose: true,
    }).afterClosed().pipe(
      filter((result: StepUpDialogResult | undefined): result is StepUpDialogResult =>
        !!result?.stepUpToken && !!result.dualControlToken),
      switchMap((result) => erc3643.registerInvestor(target.assetId, target.deploymentId, body,
        { stepUpToken: result.stepUpToken!, dualControlToken: result.dualControlToken! })),
      map(() => undefined),
    )),
  );
}
