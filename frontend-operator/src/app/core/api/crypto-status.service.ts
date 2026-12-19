import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { CryptoStatus, watchCryptoStatus } from '@registerwerk/ui';
import { Observable, Subject, shareReplay } from 'rxjs';
import { environment } from '../../../environments/environment';

/** Whether a signature algorithm is declared broken. One poll per portal, shared by the banner and the pages. */
@Injectable({ providedIn: 'root' })
export class CryptoStatusService {
  private readonly http = inject(HttpClient);
  private readonly refresh$ = new Subject<void>();

  readonly status$: Observable<CryptoStatus> = watchCryptoStatus(this.http, environment.apiUrl, this.refresh$)
    .pipe(shareReplay({ bufferSize: 1, refCount: true }));

  /** Asks again now, for example after opening or closing a break-glass window. */
  refresh(): void {
    this.refresh$.next();
  }
}
