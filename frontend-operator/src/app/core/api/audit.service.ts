import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams, HttpResponse } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { DualControlTokens, dualControlHeaders } from './dual-control-headers';
import { AuditEvent, AuditFilterParams, ChainVerificationResult, PageResponse } from '../models';

export interface SigningKeyInfo {
  configured: boolean;
  name: string | null;
  ed25519PublicKeyBase64: string | null;
  mlDsa65PublicKeyBase64: string | null;
  createdAt: string | null;
}

@Injectable({ providedIn: 'root' })
export class AuditService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/audit/events`;
  private readonly auditBase = `${environment.apiUrl}/audit`;

  searchEvents(params: AuditFilterParams = {}): Observable<PageResponse<AuditEvent>> {
    let httpParams = new HttpParams();
    if (params.eventType) httpParams = httpParams.set('eventType', params.eventType);
    if (params.subjectType) httpParams = httpParams.set('subjectType', params.subjectType);
    if (params.subjectId) httpParams = httpParams.set('subjectId', params.subjectId);
    if (params.actorId) httpParams = httpParams.set('actorId', params.actorId);
    if (params.from) httpParams = httpParams.set('from', params.from);
    if (params.to) httpParams = httpParams.set('to', params.to);
    if (params.page != null) httpParams = httpParams.set('page', params.page.toString());
    if (params.size != null) httpParams = httpParams.set('size', params.size.toString());

    return this.http.get<PageResponse<AuditEvent>>(this.base, { params: httpParams });
  }

  /** KYC/jurisdiction-approval overrides — REGISTRY_ADMIN decisions overriding an automated KYC outcome. */
  kycOverrideReport(params: {
    jurisdiction?: string;
    from?: string;
    to?: string;
    page?: number;
    size?: number;
  } = {}): Observable<PageResponse<AuditEvent>> {
    let httpParams = new HttpParams();
    if (params.jurisdiction) httpParams = httpParams.set('jurisdiction', params.jurisdiction);
    if (params.from) httpParams = httpParams.set('from', params.from);
    if (params.to) httpParams = httpParams.set('to', params.to);
    if (params.page != null) httpParams = httpParams.set('page', params.page.toString());
    if (params.size != null) httpParams = httpParams.set('size', params.size.toString());

    return this.http.get<PageResponse<AuditEvent>>(`${this.auditBase}/reports/kyc-overrides`, { params: httpParams });
  }

  /** CSV/evidence export for a date range or case, honoring the current search filters. */
  exportEvents(params: AuditFilterParams = {}): Observable<Blob> {
    let httpParams = new HttpParams();
    if (params.eventType) httpParams = httpParams.set('eventType', params.eventType);
    if (params.subjectType) httpParams = httpParams.set('subjectType', params.subjectType);
    if (params.subjectId) httpParams = httpParams.set('subjectId', params.subjectId);
    if (params.actorId) httpParams = httpParams.set('actorId', params.actorId);
    if (params.from) httpParams = httpParams.set('from', params.from);
    if (params.to) httpParams = httpParams.set('to', params.to);
    return this.http.get(`${this.base}/export`, { params: httpParams, responseType: 'blob' });
  }

  /** Signed evidence export — same filters, plus per-row hash-chain columns and a hybrid
   *  (Ed25519 + ML-DSA-65) signature of the file in its trailer. Capped at 10,000 rows
   *  (`X-Export-Truncated`). Returns the full response so the caller can read the headers. */
  exportEventsSigned(params: AuditFilterParams = {}): Observable<HttpResponse<Blob>> {
    let httpParams = new HttpParams();
    if (params.eventType) httpParams = httpParams.set('eventType', params.eventType);
    if (params.subjectType) httpParams = httpParams.set('subjectType', params.subjectType);
    if (params.subjectId) httpParams = httpParams.set('subjectId', params.subjectId);
    if (params.actorId) httpParams = httpParams.set('actorId', params.actorId);
    if (params.from) httpParams = httpParams.set('from', params.from);
    if (params.to) httpParams = httpParams.set('to', params.to);
    return this.http.get(`${this.base}/export/signed`, {
      params: httpParams, responseType: 'blob', observe: 'response',
    });
  }

  /** The public keys needed to independently verify a signed export / per-row signature. */
  signingKey(): Observable<SigningKeyInfo> {
    return this.http.get<SigningKeyInfo>(`${this.auditBase}/signing-key`);
  }

  getEvent(id: string): Observable<AuditEvent> {
    return this.http.get<AuditEvent>(`${this.base}/${id}`);
  }

  chainStatus(): Observable<ChainVerificationResult> {
    return this.http.get<ChainVerificationResult>(`${this.auditBase}/chain/status`);
  }

  verifyChainNow(): Observable<ChainVerificationResult> {
    return this.http.post<ChainVerificationResult>(`${this.auditBase}/chain/verify`, {});
  }

  private ackQuery(note: string): string {
    return note.trim() ? `?note=${encodeURIComponent(note.trim())}` : '';
  }

  /** Request path (with query) of the acknowledgement; the second approver's token is bound to exactly this. */
  chainAckPath(id: string, note: string): string {
    return `/api/v1/audit/verification/${encodeURIComponent(id)}/ack${this.ackQuery(note)}`;
  }

  /**
   * Dual-control acknowledgement of a broken verification verdict (`AUDIT_CHAIN_VERIFICATION_ACK`, REGISTRY_ADMIN).
   * The second approver's token must be bound to `POST` + {@link chainAckPath}.
   */
  acknowledgeChainVerification(id: string, note: string, tokens: DualControlTokens): Observable<void> {
    return this.http.post<void>(
      `${this.auditBase}/verification/${encodeURIComponent(id)}/ack${this.ackQuery(note)}`, {},
      { headers: dualControlHeaders(tokens) });
  }
}
