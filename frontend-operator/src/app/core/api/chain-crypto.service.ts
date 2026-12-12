import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { AlgorithmOverride, AlgorithmOverrideGrant, ChainCapability, ChainCapabilityUpdate } from '../models';
import { DualControlTokens, dualControlHeaders } from './dual-control-headers';

/** The chain capability registry and the break-glass windows of the emergency switch. */
@Injectable({ providedIn: 'root' })
export class ChainCryptoService {
  private readonly http = inject(HttpClient);
  private readonly capabilitiesUrl = `${environment.apiUrl}/admin/chain-capabilities`;
  private readonly overridesUrl = `${environment.apiUrl}/admin/crypto/algorithm-overrides`;

  capabilities(): Observable<ChainCapability[]> {
    return this.http.get<ChainCapability[]>(this.capabilitiesUrl);
  }

  updateCapability(id: string, update: ChainCapabilityUpdate, stepUpToken: string): Observable<ChainCapability> {
    return this.http.put<ChainCapability>(`${this.capabilitiesUrl}/${id}`, update, { headers: bearer(stepUpToken) });
  }

  overrides(): Observable<AlgorithmOverride[]> {
    return this.http.get<AlgorithmOverride[]>(this.overridesUrl);
  }

  /** Step-up and a second approver: it reopens signing with an algorithm declared broken. */
  openBreakGlass(grant: AlgorithmOverrideGrant, tokens: DualControlTokens): Observable<AlgorithmOverride> {
    return this.http.post<AlgorithmOverride>(this.overridesUrl, grant, { headers: dualControlHeaders(tokens) });
  }

  closeBreakGlass(id: string, stepUpToken: string): Observable<AlgorithmOverride> {
    return this.http.delete<AlgorithmOverride>(`${this.overridesUrl}/${id}`, { headers: bearer(stepUpToken) });
  }
}

function bearer(stepUpToken: string): HttpHeaders {
  return new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
}
