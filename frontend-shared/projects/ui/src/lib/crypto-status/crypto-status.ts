import { HttpContext, type HttpClient } from '@angular/common/http';
import { EMPTY, NEVER, Observable, merge, timer } from 'rxjs';
import { catchError, switchMap } from 'rxjs/operators';
import { SUPPRESS_ERROR_TOAST } from '../error-context';

/*
 * What `GET /api/v1/crypto/status` says: has the operator declared a signature algorithm broken, and (for staff) what
 * does that stop. No Angular DI here; each portal wraps `watchCryptoStatus` in a one-line @Injectable.
 */

export interface CryptoBreakGlass {
  algorithm: string;
  reason: string;
  expiresAt: string;
}

export interface CryptoBlockedChain {
  chainIdentifier: string;
  chainDisplayName: string;
  accountModel: string;
  scheme: string;
  /** A break-glass window currently lets this chain sign anyway. */
  overridden: boolean;
}

export interface CryptoStatus {
  level: 'OK' | 'BROKEN';
  brokenAlgorithms: string[];
  deprecatedAlgorithms: string[];
  /** Empty for customers. */
  breakGlass: CryptoBreakGlass[];
  /** Empty for customers. */
  blockedChains: CryptoBlockedChain[];
}

/**
 * The status now, then every `intervalMs` and whenever `refresh` emits. A failed request emits nothing: the last known
 * status stays on screen, and the next tick tries again.
 */
export function watchCryptoStatus(
  http: HttpClient,
  apiUrl: string,
  refresh: Observable<unknown> = NEVER,
  intervalMs = 60_000,
): Observable<CryptoStatus> {
  const inline = { context: new HttpContext().set(SUPPRESS_ERROR_TOAST, true) };
  return merge(timer(0, intervalMs), refresh).pipe(
    switchMap(() => http.get<CryptoStatus>(`${apiUrl}/crypto/status`, inline).pipe(catchError(() => EMPTY))),
  );
}
