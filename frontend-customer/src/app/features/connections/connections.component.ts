import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe, NgTemplateOutlet } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { PageHeaderComponent } from '@registerwerk/ui';
import { forkJoin, of } from 'rxjs';
import { ConnectionService } from '../../core/api/connection.service';
import { AuthService } from '../../core/auth/auth.service';
import { Connection, ConnectionParty, ConnectionSides, ConnectionStatus } from '../../core/models';

const STATUS_LABELS: Record<ConnectionStatus, string> = {
  REQUESTED: 'Waiting for an answer',
  ACCEPTED: 'Connected',
  DECLINED: 'Declined',
  WITHDRAWN: 'Withdrawn',
  REVOKED: 'Ended',
};

type Action = 'accept' | 'decline' | 'withdraw' | 'revoke';

/** Issuers ask an investor they know to connect; the investor agrees or refuses. */
@Component({
  selector: 'app-connections',
  standalone: true,
  imports: [
    DatePipe, NgTemplateOutlet, FormsModule, MatButtonModule, MatCardModule, MatFormFieldModule, MatIconModule,
    MatInputModule, MatProgressSpinnerModule, PageHeaderComponent,
  ],
  styles: [`
    .intro { color: var(--rw-text-secondary); font-size: 14px; line-height: 1.6; max-width: 760px; margin: 0 0 20px; }
    mat-card { margin-bottom: 20px; }
    h2 { font-size: 13px; font-weight: 600; text-transform: uppercase; letter-spacing: 0.5px; color: var(--rw-text-muted); margin: 0 0 12px; }
    h3 { margin: 0; font-size: 15px; font-weight: 700; }
    .row { display: flex; gap: 12px; align-items: center; justify-content: space-between; flex-wrap: wrap; padding: 12px 0; border-top: 1px solid var(--rw-border); }
    .row > div:first-child { min-width: 0; flex: 1 1 280px; }
    .sub { display: block; font-size: 12px; color: var(--rw-text-muted); margin-top: 4px; overflow-wrap: anywhere; }
    .find { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; }
    .find mat-form-field { flex: 1 1 320px; }
    .actions { display: flex; gap: 8px; flex-wrap: wrap; }
    .error { color: var(--rw-text-danger); font-size: 13px; margin: 8px 0; }
    .done { color: var(--rw-approved-fg); font-size: 13px; margin: 8px 0; }
    .state { display: flex; align-items: center; gap: 12px; padding: 40px; color: var(--rw-text-muted); justify-content: center; }
  `],
  template: `
    <div class="page-container">
      <app-page-header title="Connections" subtitle="Issuers and investors who agreed to deal with each other" />

      @if (loading()) {
        <div class="state"><mat-spinner diameter="32" /></div>
      } @else if (loadError()) {
        <div class="state" role="alert">
          <span>Your connections could not be loaded.</span>
          <button mat-stroked-button type="button" (click)="load()">Retry</button>
        </div>
      } @else {
        @if (done()) { <p class="done" role="status">{{ done() }}</p> }
        @if (error()) { <p class="error" role="alert">{{ error() }}</p> }

        @if (!sides().canRequest && !sides().canAnswer) {
          <p class="intro">Connections are made by issuers and investors. Your account acts for neither.</p>
        }

        @if (sides().canRequest) {
          <p class="intro">
            Ask an investor you already know to connect. You need their entity number or the e-mail address of one of
            their users; there is no list of other companies. Until they accept, you see nothing but their name.
          </p>
          @if (!readOnly) {
            <mat-card appearance="outlined">
              <mat-card-content>
                <h2>Find an investor</h2>
                <form class="find" (ngSubmit)="find()">
                  <mat-form-field appearance="outline" subscriptSizing="dynamic">
                    <mat-label>Entity number or e-mail address</mat-label>
                    <input matInput name="identifier" autocomplete="off" maxlength="320" [(ngModel)]="identifier"
                           (ngModelChange)="found.set(null)">
                  </mat-form-field>
                  <button mat-stroked-button type="submit" [disabled]="!identifier.trim() || busy()">
                    <mat-icon>search</mat-icon> Look up
                  </button>
                </form>
                @if (found(); as party) {
                  <div class="row">
                    <div><h3>{{ party.name }}</h3><span class="sub">{{ party.entityNumber }}</span></div>
                    <button mat-flat-button type="button" [disabled]="busy()" (click)="send(party)">Send request</button>
                  </div>
                }
              </mat-card-content>
            </mat-card>
          }
          <mat-card appearance="outlined">
            <mat-card-content>
              <h2>Your investors</h2>
              @for (connection of outgoing(); track connection.id) {
                <ng-container *ngTemplateOutlet="row; context: { c: connection, party: connection.target, mine: true }" />
              } @empty {
                <p class="intro">You have not asked any investor yet.</p>
              }
            </mat-card-content>
          </mat-card>
        }

        @if (sides().canAnswer) {
          <p class="intro">
            An issuer you connect with can choose you as an investor in a new issuance. Nothing else is shared, and you
            can end the connection at any time.
          </p>
          <mat-card appearance="outlined">
            <mat-card-content>
              <h2>Issuers who asked you</h2>
              @for (connection of incoming(); track connection.id) {
                <ng-container *ngTemplateOutlet="row; context: { c: connection, party: connection.requester, mine: false }" />
              } @empty {
                <p class="intro">No issuer has asked to connect.</p>
              }
            </mat-card-content>
          </mat-card>
        }
      }
    </div>

    <ng-template #row let-c="c" let-party="party" let-mine="mine">
      <div class="row">
        <div>
          <h3>{{ party.name }}</h3>
          <span class="sub">{{ party.entityNumber }} · {{ label(c) }}</span>
          <span class="sub">Asked {{ c.requestedAt | date: 'medium' }}</span>
        </div>
        @if (!readOnly) {
          <div class="actions">
            @if (c.status === 'REQUESTED' && mine) {
              <button mat-stroked-button type="button" [disabled]="busy()" (click)="act(c, 'withdraw')">Withdraw</button>
            }
            @if (c.status === 'REQUESTED' && !mine) {
              <button mat-flat-button type="button" [disabled]="busy()" (click)="act(c, 'accept')">Accept</button>
              <button mat-stroked-button type="button" [disabled]="busy()" (click)="act(c, 'decline')">Decline</button>
            }
            @if (c.status === 'ACCEPTED') {
              @if (ending() === c.id) {
                <button mat-flat-button type="button" [disabled]="busy()" (click)="act(c, 'revoke')">Yes, end it</button>
                <button mat-button type="button" (click)="ending.set(null)">Keep it</button>
              } @else {
                <button mat-stroked-button type="button" (click)="ending.set(c.id)">End connection</button>
              }
            }
          </div>
        }
      </div>
    </ng-template>
  `,
})
export class ConnectionsComponent implements OnInit {
  private readonly service = inject(ConnectionService);
  private readonly auth = inject(AuthService);

  readonly sides = signal<ConnectionSides>({ canRequest: false, canAnswer: false });
  readonly outgoing = signal<Connection[]>([]);
  readonly incoming = signal<Connection[]>([]);
  readonly found = signal<ConnectionParty | null>(null);
  readonly ending = signal<string | null>(null);
  readonly loading = signal(true);
  readonly loadError = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly done = signal('');
  readonly readOnly = this.auth.isImpersonationReadOnly();
  identifier = '';

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.loadError.set(false);
    this.service.sides().subscribe({
      next: sides => {
        this.sides.set(sides);
        this.refresh();
      },
      error: () => this.failLoad(),
    });
  }

  label(connection: Connection): string {
    return STATUS_LABELS[connection.status];
  }

  find(): void {
    if (!this.identifier.trim() || this.busy()) return;
    this.start();
    this.service.lookup(this.identifier).subscribe({
      next: party => {
        this.found.set(party);
        this.busy.set(false);
      },
      error: err => this.fail(err, 'The lookup failed.'),
    });
  }

  send(party: ConnectionParty): void {
    this.start();
    this.service.request(party.entityId).subscribe({
      next: () => {
        this.identifier = '';
        this.found.set(null);
        this.finish(`Request sent to ${party.name}.`);
      },
      error: err => this.fail(err, 'The request could not be sent.'),
    });
  }

  act(connection: Connection, action: Action): void {
    this.start();
    this.service.act(connection.id, action).subscribe({
      next: result => this.finish(`${this.label(result)}.`),
      error: err => this.fail(err, 'That did not work.'),
    });
  }

  private start(): void {
    this.busy.set(true);
    this.error.set('');
    this.done.set('');
  }

  private finish(message: string): void {
    this.busy.set(false);
    this.ending.set(null);
    this.done.set(message);
    this.refresh();
  }

  private fail(err: HttpErrorResponse, fallback: string): void {
    this.busy.set(false);
    this.error.set(err.error?.message ?? fallback);
  }

  private refresh(): void {
    const { canRequest, canAnswer } = this.sides();
    forkJoin({
      outgoing: canRequest ? this.service.outgoing() : of([] as Connection[]),
      incoming: canAnswer ? this.service.incoming() : of([] as Connection[]),
    }).subscribe({
      next: ({ outgoing, incoming }) => {
        this.outgoing.set(outgoing);
        this.incoming.set(incoming);
        this.loading.set(false);
      },
      error: () => this.failLoad(),
    });
  }

  private failLoad(): void {
    this.loading.set(false);
    this.loadError.set(true);
  }
}
