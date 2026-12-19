import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpContext } from '@angular/common/http';
import { SUPPRESS_ERROR_TOAST } from '@registerwerk/ui';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { KeyMigration, KeyMigrationWallet } from '../models';

/** The holder's requests to move their positions to a new wallet. */
@Injectable({ providedIn: 'root' })
export class KeyMigrationService {
  private readonly http = inject(HttpClient);
  private readonly url = `${environment.apiUrl}/me/key-migrations`;
  /** The page shows refusals next to the form that caused them. */
  private readonly inline = { context: new HttpContext().set(SUPPRESS_ERROR_TOAST, true) };

  mine(): Observable<KeyMigration[]> {
    return this.http.get<KeyMigration[]>(this.url);
  }

  wallets(): Observable<KeyMigrationWallet[]> {
    return this.http.get<KeyMigrationWallet[]>(`${this.url}/wallets`);
  }

  /** The text to sign with the new wallet. */
  message(oldWalletAddress: string, newWalletAddress: string): Observable<{ message: string }> {
    return this.http.post<{ message: string }>(`${this.url}/message`, { oldWalletAddress, newWalletAddress }, this.inline);
  }

  request(body: {
    oldWalletAddress: string; newWalletAddress: string; reason: string; signature?: string;
  }): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(this.url, body, this.inline);
  }

  cancel(id: string, reason: string): Observable<KeyMigration> {
    return this.http.post<KeyMigration>(`${this.url}/${id}/cancel`, { reason }, this.inline);
  }
}
