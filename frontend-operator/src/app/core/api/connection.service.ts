import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { Connection, PageResponse } from '../models';

@Injectable({ providedIn: 'root' })
export class ConnectionService {
  private readonly http = inject(HttpClient);

  /** Every connection request between an issuer and an investor, newest first. */
  list(page: number, size: number): Observable<PageResponse<Connection>> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<PageResponse<Connection>>(`${environment.apiUrl}/admin/connections`, { params });
  }
}
