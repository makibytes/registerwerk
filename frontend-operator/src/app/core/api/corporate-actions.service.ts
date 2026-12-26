import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { CorporateAction, HeldEntitlement } from '../models';

/** The proposal queue answers with less than the per-asset list: no attestation or settlement details. */
export type CorporateActionProposal = Pick<CorporateAction,
  'id' | 'assetId' | 'actionType' | 'status' | 'announcementDate' | 'recordDate' | 'paymentDate'
  | 'ratioNumerator' | 'ratioDenominator' | 'amountPerUnit' | 'totalAmount' | 'currency'>;

@Injectable({ providedIn: 'root' })
export class CorporateActionsService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/corporate-actions`;

  downloadPositionStatement(entityId: string): Observable<Blob> {
    return this.http.get(
      `${environment.apiUrl}/customers/${entityId}/statements`,
      { responseType: 'blob' },
    );
  }

  downloadTaxCertificate(entityId: string, year: number): Observable<Blob> {
    return this.http.get(
      `${environment.apiUrl}/customers/${entityId}/tax-certificates/${year}`,
      { responseType: 'blob' },
    );
  }

  listForAsset(assetId: string): Observable<CorporateAction[]> {
    return this.http.get<CorporateAction[]>(this.base, { params: { assetId } });
  }

  listHeldEntitlements(assetId: string): Observable<HeldEntitlement[]> {
    return this.http.get<HeldEntitlement[]>(`${this.base}/held-entitlements`, { params: { assetId } });
  }

  /**
   * Records that a held entitlement has been paid. Step-up and a second approver; the second token may only be missing
   * while fewer than two admins are enrolled, and the backend decides that.
   */
  payHeldEntitlement(corporateActionId: string, entryId: string, reference: string, stepUpToken: string,
                     dualControlToken?: string): Observable<void> {
    let headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
    if (dualControlToken) headers = headers.set('X-Dual-Control-Token', dualControlToken);
    return this.http.post<void>(`${this.base}/${corporateActionId}/held-entitlements/${entryId}/pay`, { reference },
      { headers });
  }

  /** Every issuer-submitted proposal awaiting review, across all assets, oldest first. */
  listPendingProposals(): Observable<CorporateActionProposal[]> {
    return this.http.get<CorporateActionProposal[]>(`${this.base}/proposals`);
  }

  /** The registry proposes to repay part of a bond's nominal; a second registry admin approves the proposal. */
  proposePartialRedemption(body: { assetId: string; paymentDate: string; amountPerUnit: number; notes?: string },
                           stepUpToken: string): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
    return this.http.post<CorporateAction>(`${this.base}/partial-redemptions`, body, { headers });
  }

  approveProposal(corporateActionId: string, stepUpToken: string): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
    return this.http.post<CorporateAction>(`${this.base}/${corporateActionId}/approve-proposal`, {}, { headers });
  }

  rejectProposal(corporateActionId: string, reason: string, stepUpToken: string): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
    return this.http.post<CorporateAction>(`${this.base}/${corporateActionId}/reject-proposal`, { reason }, { headers });
  }

  /**
   * Operator confirmation — the second of the two required settlement-approval parties, after
   * the issuer's own attestation (or an operator override). Renamed from `approveSettlement`:
   * this no longer requires a second operator (dual control) — the issuer/operator split is the
   * cross-org control that replaces same-org 2x-operator dual control.
   */
  confirmSettlement(corporateActionId: string, stepUpToken: string, payoutDigest?: string | null): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
    // The digest of the computed amounts the operator reviewed: when the amounts were re-computed since, the
    // backend refuses (409) instead of confirming amounts the operator never saw.
    return this.http.post<CorporateAction>(`${this.base}/${corporateActionId}/confirm-settlement`,
      payoutDigest ? { payoutDigest } : {}, { headers });
  }

  /** Audited escape hatch for an issuer who never logs in to attest themselves. */
  overrideAttestation(corporateActionId: string, reason: string, stepUpToken: string): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}` });
    return this.http.post<CorporateAction>(`${this.base}/${corporateActionId}/override-attestation`, { reason }, { headers });
  }

  /**
   * Manual fallback for every settlement path with no automated on-chain adapter (e.g. SPLIT,
   * which has no on-chain split primitive on any supported standard). Requires a second approver
   * (Vieraugenprinzip) — this is the one place a free-text claim becomes register truth with no
   * counterparty.
   */
  markSettled(corporateActionId: string, reference: string, stepUpToken: string, dualControlToken: string): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}`, 'X-Dual-Control-Token': dualControlToken });
    return this.http.post<CorporateAction>(`${this.base}/${corporateActionId}/mark-settled`, { reference }, { headers });
  }

  /** Unwinds an already-live announcement (registrar act) — operator-only, dual control. */
  cancel(corporateActionId: string, reason: string, stepUpToken: string, dualControlToken: string): Observable<CorporateAction> {
    const headers = new HttpHeaders({ Authorization: `Bearer ${stepUpToken}`, 'X-Dual-Control-Token': dualControlToken });
    return this.http.post<CorporateAction>(`${this.base}/${corporateActionId}/cancel`, { reason }, { headers });
  }

  downloadConfirmation(corporateActionId: string): Observable<Blob> {
    return this.http.get(`${this.base}/${corporateActionId}/confirmation`, { responseType: 'blob' });
  }

  downloadIso20022Confirmation(corporateActionId: string): Observable<Blob> {
    return this.http.get(`${this.base}/${corporateActionId}/confirmation/iso20022`, { responseType: 'blob' });
  }
}
