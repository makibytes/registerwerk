import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { IdentityMethod, KeyMigration, KeyMigrationRequest, RegisterDivergenceCase } from '../models';
import { DualControlTokens, dualControlHeaders } from './dual-control-headers';

/** Holder key migrations and the divergence cases the monitor opens. */
@Injectable({ providedIn: 'root' })
export class KeyMigrationService {
  private readonly http = inject(HttpClient);
  private readonly url = `${environment.apiUrl}/holder-key-migrations`;
  private readonly divergenceUrl = `${environment.apiUrl}/register-divergences`;

  list(): Observable<KeyMigration[]> {
    return this.http.get<KeyMigration[]>(this.url);
  }

  request(request: KeyMigrationRequest): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(this.url, request);
  }

  verifyIdentity(id: string, body: { method: IdentityMethod; evidence: string }, stepUpToken: string): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/identity`, body, { headers: bearer(stepUpToken) });
  }

  freeze(id: string): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/freeze`, null);
  }

  /** Step-up and a second approver: it forces the transfers. */
  execute(id: string, tokens: DualControlTokens): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/execute`, null, { headers: dualControlHeaders(tokens) });
  }

  recordTransfer(
    id: string, itemId: string, body: { txHash?: string; statement?: string }, tokens: DualControlTokens,
  ): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/items/${itemId}/transfer`, body,
      { headers: dualControlHeaders(tokens) });
  }

  refresh(id: string): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/refresh`, null);
  }

  reject(id: string, reason: string, stepUpToken: string): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/reject`, { reason }, { headers: bearer(stepUpToken) });
  }

  divergences(): Observable<RegisterDivergenceCase[]> {
    return this.http.get<RegisterDivergenceCase[]>(this.divergenceUrl);
  }

  resolveDivergence(id: string, resolution: string, stepUpToken: string): Observable<RegisterDivergenceCase> {
    return this.http.post<RegisterDivergenceCase>(`${this.divergenceUrl}/${id}/resolve`, { resolution },
      { headers: bearer(stepUpToken) });
  }
}

function bearer(stepUpToken: string): HttpHeaders {
  return new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
}
