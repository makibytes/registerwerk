import { HttpClient, HttpContext, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { SUPPRESS_ERROR_TOAST } from '@registerwerk/ui';
import { environment } from '../../../environments/environment';
import { BackendPageResponse } from '../models';

export type StatementOccasion = 'INITIAL_ENTRY' | 'CHANGE' | 'ANNUAL' | 'ON_DEMAND';

export const STATEMENT_OCCASIONS: Record<StatementOccasion, string> = {
  INITIAL_ENTRY: 'First entry',
  CHANGE: 'Change',
  ANNUAL: 'Annual',
  ON_DEMAND: 'On request',
};

/** A statement the register issued to the company; `id` is the printed verification number. */
export interface OwnRegisterStatement {
  id: string;
  assetId: string;
  assetName: string | null;
  isin: string | null;
  trigger: StatementOccasion;
  nominalAmount: number;
  walletAddress: string | null;
  contentDigest: string;
  deliveryStatus: 'PENDING' | 'DELIVERED' | 'FAILED';
  issuedAt: string;
}

export interface StatementVerification {
  match: boolean;
  issuedOn: string | null;
  trigger: StatementOccasion | null;
}

@Injectable({ providedIn: 'root' })
export class RegisterStatementService {
  private readonly http = inject(HttpClient);

  own(page: number, size: number): Observable<BackendPageResponse<OwnRegisterStatement>> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<BackendPageResponse<OwnRegisterStatement>>(`${environment.apiUrl}/me/register-statements`, { params });
  }

  /** The public check of a printed statement; needs no sign-in. The page shows failures itself. */
  verify(id: string, digest: string): Observable<StatementVerification> {
    return this.http.get<StatementVerification>(
      `${environment.apiUrl}/public/register-statements/${encodeURIComponent(id)}/verification`,
      { params: new HttpParams().set('digest', digest), context: new HttpContext().set(SUPPRESS_ERROR_TOAST, true) });
  }
}
