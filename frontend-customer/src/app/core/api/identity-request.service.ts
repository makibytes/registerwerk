import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { IdentityRegistryEntry } from './erc3643.service';

export interface IdentityRegistrationRequest {
  id: string;
  walletAddress: string;
  status: 'OPEN' | 'REGISTERED' | 'REJECTED';
  requestedAt: string;
  decidedAt: string | null;
  decisionReason: string | null;
}

/** The company's own wallets and requests for one deployment; other holders are never included. */
export interface OwnIdentityStatus {
  /** Whether the register records an identity registry for the deployment. */
  registryKnown: boolean;
  registrations: IdentityRegistryEntry[];
  /** Newest first. */
  requests: IdentityRegistrationRequest[];
}

@Injectable({ providedIn: 'root' })
export class IdentityRequestService {
  private readonly http = inject(HttpClient);

  ownStatus(assetId: string, deploymentId: string): Observable<OwnIdentityStatus> {
    const params = new HttpParams().set('assetId', assetId).set('deploymentId', deploymentId);
    return this.http.get<OwnIdentityStatus>(`${environment.apiUrl}/me/identity-status`, { params });
  }

  requestIdentityRegistration(body: {
    assetId: string;
    deploymentId: string;
    walletAddress: string;
    note?: string;
  }): Observable<IdentityRegistrationRequest> {
    return this.http.post<IdentityRegistrationRequest>(
      `${environment.apiUrl}/me/identity-registration-requests`,
      body,
    );
  }
}
