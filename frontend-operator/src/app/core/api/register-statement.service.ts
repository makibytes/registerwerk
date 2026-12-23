import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { PageResponse } from '../models';

export type StatementDeliveryStatus = 'PENDING' | 'DELIVERED' | 'FAILED';

/** One issued register statement (§ 19 eWpG); `id` is the printed verification number. */
export interface RegisterStatement {
  id: string;
  holderId: string;
  assetId: string;
  assetName: string | null;
  investorId: string;
  investorName: string | null;
  trigger: 'INITIAL_ENTRY' | 'CHANGE' | 'ANNUAL' | 'ON_DEMAND';
  nominalAmount: number;
  walletAddress: string | null;
  contentDigest: string;
  deliveryStatus: StatementDeliveryStatus;
  deliveryError: string | null;
  issuedAt: string;
  deliveredAt: string | null;
}

export const STATEMENT_OCCASIONS: Record<RegisterStatement['trigger'], string> = {
  INITIAL_ENTRY: 'First entry',
  CHANGE: 'Change',
  ANNUAL: 'Annual',
  ON_DEMAND: 'On request',
};

@Injectable({ providedIn: 'root' })
export class RegisterStatementService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/register-statements`;

  list(deliveryStatus: StatementDeliveryStatus | null, page: number, size: number): Observable<PageResponse<RegisterStatement>> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (deliveryStatus) params = params.set('deliveryStatus', deliveryStatus);
    return this.http.get<PageResponse<RegisterStatement>>(this.base, { params });
  }

  /** Issues a new statement of the holder's current entry and e-mails it. 409 for a collective entry. */
  issue(holderId: string): Observable<RegisterStatement> {
    return this.http.post<RegisterStatement>(`${this.base}/holders/${holderId}/issue`, {});
  }
}
