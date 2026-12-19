import { HttpClient, HttpContext } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { SUPPRESS_ERROR_TOAST } from '@registerwerk/ui';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { Connection, ConnectionParty, ConnectionSides } from '../models';

/** Connections between issuers and investors. Callers show failures where they happen, so no error toast. */
@Injectable({ providedIn: 'root' })
export class ConnectionService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/connections`;
  private readonly quiet = () => ({ context: new HttpContext().set(SUPPRESS_ERROR_TOAST, true) });

  sides(): Observable<ConnectionSides> {
    return this.http.get<ConnectionSides>(`${this.base}/side`, this.quiet());
  }

  /** By entity number or by the e-mail address of one of the investor's users. */
  lookup(identifier: string): Observable<ConnectionParty> {
    const value = identifier.trim();
    return this.http.post<ConnectionParty>(`${this.base}/lookup`,
      value.includes('@') ? { email: value } : { entityNumber: value }, this.quiet());
  }

  request(targetEntityId: string): Observable<Connection> {
    return this.http.post<Connection>(this.base, { targetEntityId }, this.quiet());
  }

  outgoing(): Observable<Connection[]> {
    return this.http.get<Connection[]>(`${this.base}/outgoing`, this.quiet());
  }

  incoming(): Observable<Connection[]> {
    return this.http.get<Connection[]>(`${this.base}/incoming`, this.quiet());
  }

  act(id: string, action: 'accept' | 'decline' | 'withdraw' | 'revoke'): Observable<Connection> {
    return this.http.post<Connection>(`${this.base}/${id}/${action}`, {}, this.quiet());
  }
}
