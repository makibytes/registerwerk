import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { DualControlTokens, dualControlHeaders } from './dual-control-headers';

export interface Erc3643Suite {
  id: string;
  assetDeploymentId: string;
  tokenAddress: string;
  identityRegistryAddress: string;
  identityRegistryStorage: string;
  complianceAddress: string;
  claimTopicsRegistry: string;
  trustedIssuersRegistry: string;
  isConfidential: boolean;
  createdAt: string;
}

export interface IdentityRegistryEntry {
  id: string;
  suiteId: string;
  walletAddress: string;
  onchainIdentityId: string;
  identityAddress: string;
  legalEntityId: string;
  entityName: string;
  countryCode: number | null;
  registeredAt: string;
  registeredByTx: string | null;
  syncStatus: 'READY' | 'PENDING' | 'UPDATING';
  active: boolean;
  verified: boolean;
}

export interface ComplianceStatus {
  suiteId: string;
  investorCount: number;
  maxInvestors: number | null;
  maxBalance: string | null;
  transferCooldown: number | null;
  blockedCountries: number[];
  modules: { id: string; moduleAddress: string; moduleType: string; active: boolean }[];
}

export interface TrustedIssuer {
  id: string;
  suiteId: string;
  issuerAddress: string;
  claimTopics: number[];
  legalEntityId: string | null;
  addedAt: string;
  removedAt: string | null;
}

export interface ClaimTopic {
  id: string;
  suiteId: string;
  topic: number;
  label: string;
}

@Injectable({ providedIn: 'root' })
export class Erc3643Service {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/assets`;

  // The suite reads answer null (204) for a deployment without a T-REX suite.
  private suiteUrl(assetId: string, deploymentId: string): string {
    return `${this.base}/${assetId}/erc3643/${deploymentId}`;
  }

  getSuite(assetId: string, deploymentId: string): Observable<Erc3643Suite | null> {
    return this.http.get<Erc3643Suite | null>(`${this.suiteUrl(assetId, deploymentId)}/suite`);
  }

  getIdentityRegistry(assetId: string, deploymentId: string): Observable<IdentityRegistryEntry[] | null> {
    return this.http.get<IdentityRegistryEntry[] | null>(`${this.suiteUrl(assetId, deploymentId)}/identity-registry`);
  }

  registerInvestor(assetId: string, deploymentId: string, body: {
    walletAddress: string; legalEntityId: string; chainConfigId: string; countryCode: number;
  }, tokens: DualControlTokens): Observable<IdentityRegistryEntry> {
    return this.http.post<IdentityRegistryEntry>(`${this.suiteUrl(assetId, deploymentId)}/identity-registry`, body,
      { headers: dualControlHeaders(tokens) });
  }

  removeInvestor(assetId: string, deploymentId: string, entryId: string, tokens: DualControlTokens): Observable<void> {
    return this.http.delete<void>(`${this.suiteUrl(assetId, deploymentId)}/identity-registry/${entryId}`,
      { headers: dualControlHeaders(tokens) });
  }

  getComplianceStatus(assetId: string, deploymentId: string): Observable<ComplianceStatus | null> {
    return this.http.get<ComplianceStatus | null>(`${this.suiteUrl(assetId, deploymentId)}/compliance-status`);
  }

  addTrustedIssuer(assetId: string, deploymentId: string, body: {
    issuerAddress: string; claimTopics: number[]; legalEntityId?: string;
  }): Observable<void> {
    return this.http.post<void>(`${this.suiteUrl(assetId, deploymentId)}/trusted-issuers`, body);
  }

  removeTrustedIssuer(assetId: string, deploymentId: string, issuerId: string): Observable<void> {
    return this.http.delete<void>(`${this.suiteUrl(assetId, deploymentId)}/trusted-issuers/${issuerId}`);
  }

  getTrustedIssuers(assetId: string, deploymentId: string): Observable<TrustedIssuer[] | null> {
    return this.http.get<TrustedIssuer[] | null>(`${this.suiteUrl(assetId, deploymentId)}/trusted-issuers`);
  }

  addClaimTopic(assetId: string, deploymentId: string, body: { topic: number; label?: string }): Observable<void> {
    return this.http.post<void>(`${this.suiteUrl(assetId, deploymentId)}/claim-topics`, body);
  }

  getClaimTopics(assetId: string, deploymentId: string): Observable<ClaimTopic[] | null> {
    return this.http.get<ClaimTopic[] | null>(`${this.suiteUrl(assetId, deploymentId)}/claim-topics`);
  }

  freezeAddress(assetId: string, deploymentId: string, address: string): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/freeze`, { address });
  }

  /** Step-up + 4-eyes (`UNFREEZE`, T3-16); refused while a Sperrvermerk is active on the address. */
  unfreezeAddress(assetId: string, deploymentId: string, address: string, tokens: DualControlTokens): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/unfreeze`, { address },
      { headers: dualControlHeaders(tokens) });
  }

  pause(assetId: string, deploymentId: string): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/pause`, {});
  }

  unpause(assetId: string, deploymentId: string): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/unpause`, {});
  }

  /** Step-up + 4-eyes (`FORCED_TRANSFER_EWG24`); `to` must be an ACTIVE registered holder (P4C-2); reason >= 10 chars. */
  forcedTransfer(assetId: string, deploymentId: string, body: {
    from: string; to: string; amount: string; reason: string;
  }, tokens: DualControlTokens): Observable<{ txId: string; destinationHolder?: string | null }> {
    return this.http.post<{ txId: string; destinationHolder?: string | null }>(`${this.suiteUrl(assetId, deploymentId)}/forced-transfer`, body,
      { headers: dualControlHeaders(tokens) });
  }

  // No forcedApprove(): T-REX/ERC-3643 has no forcedApprove agent operation — the backend
  // endpoint always returns 501 (see Erc3643LifecycleService.forcedApprove).

  /** Step-up + 4-eyes (`FORCE_BURN_EWG26`). */
  forceBurn(assetId: string, deploymentId: string, body: {
    from: string; amount: string; legalBasis?: string;
  }, tokens: DualControlTokens): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/force-burn`, body,
      { headers: dualControlHeaders(tokens) });
  }

  freezePartial(assetId: string, deploymentId: string, body: { address: string; amount: string }): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/freeze-partial`, body);
  }

  /** Step-up + 4-eyes (`UNFREEZE`, T3-16); refused while a Sperrvermerk is active on the address. */
  unfreezePartial(assetId: string, deploymentId: string, body: { address: string; amount: string }, tokens: DualControlTokens): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/unfreeze-partial`, body,
      { headers: dualControlHeaders(tokens) });
  }

  /** Backend carries `@RequiresStepUp(requireSecondApprover = true, reason = "FORCED_TRANSFER_EWG24")`. */
  batchForcedTransfer(assetId: string, deploymentId: string, body: {
    froms: string[]; tos: string[]; amounts: string[];
  }, stepUpToken: string, dualControlToken: string): Observable<{ txId: string }> {
    const headers = new HttpHeaders({
      Authorization: `Bearer ${stepUpToken}`,
      'X-Dual-Control-Token': dualControlToken,
    });
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/batch-forced-transfer`, body, { headers });
  }

  batchMint(assetId: string, deploymentId: string, body: { addresses: string[]; amounts: string[] }): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/batch-mint`, body);
  }

  /** Backend carries `@RequiresStepUp(requireSecondApprover = true, reason = "FORCE_BURN_EWG26")`. */
  batchBurn(assetId: string, deploymentId: string, body: { addresses: string[]; amounts: string[] }, stepUpToken: string, dualControlToken: string): Observable<{ txId: string }> {
    const headers = new HttpHeaders({
      Authorization: `Bearer ${stepUpToken}`,
      'X-Dual-Control-Token': dualControlToken,
    });
    return this.http.post<{ txId: string }>(`${this.suiteUrl(assetId, deploymentId)}/batch-burn`, body, { headers });
  }
}
