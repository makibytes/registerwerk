import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { PageResponse } from '../models';

export type IdentityRequestStatus = 'OPEN' | 'REGISTERED' | 'REJECTED';

/** A company's request to have a wallet entered in an ERC-3643 token's identity registry. */
export interface IdentityRegistrationRequest {
  id: string;
  entityId: string;
  entityName: string | null;
  assetId: string;
  assetName: string | null;
  assetNumber: string | null;
  deploymentId: string;
  chain: string | null;
  network: string | null;
  chainConfigId: string | null;
  walletAddress: string;
  note: string | null;
  status: IdentityRequestStatus;
  requestedAt: string;
  decidedAt: string | null;
  decisionReason: string | null;
}

@Injectable({ providedIn: 'root' })
export class IdentityRequestService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/identity-registration-requests`;

  list(status: IdentityRequestStatus, page: number, size: number): Observable<PageResponse<IdentityRegistrationRequest>> {
    const params = new HttpParams().set('status', status).set('page', page).set('size', size);
    return this.http.get<PageResponse<IdentityRegistrationRequest>>(this.base, { params });
  }

  reject(id: string, reason: string): Observable<IdentityRegistrationRequest> {
    return this.http.post<IdentityRegistrationRequest>(`${this.base}/${id}/reject`, { reason });
  }
}
