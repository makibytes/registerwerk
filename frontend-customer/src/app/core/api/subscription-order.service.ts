import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { HttpHeaders } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { BackendPageResponse, Offering, SubscriptionOrder } from '../models';

@Injectable({ providedIn: 'root' })
export class SubscriptionOrderService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}`;

  submit(assetId: string, walletAddress: string, requestedAmount: number): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/assets/${assetId}/orders`, { walletAddress, requestedAmount });
  }

  /** What the company can subscribe to. */
  myOfferings(): Observable<Offering[]> {
    return this.http.get<Offering[]>(`${this.base}/me/offerings`);
  }

  myOrders(): Observable<SubscriptionOrder[]> {
    return this.http.get<SubscriptionOrder[]>(`${this.base}/me/orders`);
  }

  cancel(orderId: string): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/cancel`, {});
  }

  /** Accepts the allocation. This does not enter the register: payment and settlement follow. */
  accept(orderId: string): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/accept`, {});
  }

  // ── Issuer side ────────────────────────────────────────────────────────────

  /** Orders on one of the caller's own issuances (newest first). */
  listForAsset(assetId: string, page = 0, size = 100): Observable<BackendPageResponse<SubscriptionOrder>> {
    return this.http.get<BackendPageResponse<SubscriptionOrder>>(`${this.base}/assets/${assetId}/orders`,
      { params: { page, size } });
  }

  /** Allocates `units` (scaling an oversubscribed issue); the amount due is units x unit value x issue price. */
  allocate(orderId: string, allocatedAmount: number): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/allocate`, { allocatedAmount });
  }

  reject(orderId: string, reason: string): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/reject`, { reason });
  }

  /** Cash arrived for an accepted allocation. Step-up `SUBSCRIPTION_PAYMENT_CONFIRM` (the user's own token). */
  confirmPayment(orderId: string, body: { paidAmount: number; paymentReference: string; valueDate?: string },
                 stepUpToken?: string): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/confirm-payment`, body,
      { headers: bearer(stepUpToken) });
  }

  /** Gives an allocation back. Step-up `SUBSCRIPTION_RELEASE`. */
  release(orderId: string, reason: string, stepUpToken?: string): Observable<SubscriptionOrder> {
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/release`, { reason },
      { headers: bearer(stepUpToken) });
  }

  /**
   * Enters the position on the register (mint on a deployed asset). Needs the user's own step-up and a second
   * approver: `approvalToken` is the single-use token claimed from the approval queue for exactly this request
   * (`SUBSCRIPTION_SETTLE`, `POST /api/v1/orders/{id}/settle`, body `{}`).
   */
  settle(orderId: string, approval: { approvalToken: string; stepUpToken?: string }): Observable<SubscriptionOrder> {
    let headers = new HttpHeaders({ 'X-Dual-Control-Token': approval.approvalToken });
    if (approval.stepUpToken) headers = headers.set('Authorization', `Bearer ${approval.stepUpToken}`);
    return this.http.post<SubscriptionOrder>(`${this.base}/orders/${orderId}/settle`, {}, { headers });
  }
}

function bearer(token?: string): HttpHeaders {
  return token ? new HttpHeaders({ Authorization: `Bearer ${token}` }) : new HttpHeaders();
}
