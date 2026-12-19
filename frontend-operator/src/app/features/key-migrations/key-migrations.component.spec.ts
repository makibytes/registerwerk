import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of, throwError } from 'rxjs';
import { KeyMigrationService } from '../../core/api/key-migration.service';
import { AuthService } from '../../core/auth/auth.service';
import { KeyMigration, KeyMigrationItem, RegisterDivergenceCase } from '../../core/models';
import { stepUpDialogSpy, TOKENS } from '../../shared/components/step-up/step-up-test-helper';
import { KeyMigrationsComponent } from './key-migrations.component';

function item(patch: Partial<KeyMigrationItem> = {}): KeyMigrationItem {
    return {
        id: 'i-1', assetId: 'a-1', assetName: 'Green Bond', isin: null, deploymentId: 'd-1', chain: 'ETHEREUM',
        mode: 'TRANSFER', status: 'PENDING', amount: 100, frozen: false, txHash: null, note: null, ...patch,
    };
}

function migration(patch: Partial<KeyMigration> = {}): KeyMigration {
    return {
        id: 'm-1', legalEntityId: 'e-1', legalEntityName: 'Example AG', oldWalletAddress: '0xold',
        newWalletAddress: '0xnew', reason: 'key lost', status: 'VERIFIED', newWalletProof: 'NONE',
        requestedAt: '2026-12-01T00:00:00Z', identityMethod: 'IN_PERSON', identityEvidence: 'file 7',
        identityVerifiedAt: '2026-12-02T00:00:00Z', approvedAt: null, completedAt: null, closedReason: null,
        items: [item()], warnings: ['The old wallet still has a token administrator grant: revoke it.'], ...patch,
    };
}

function divergence(patch: Partial<RegisterDivergenceCase> = {}): RegisterDivergenceCase {
    return {
        id: 'c-1', assetId: 'a-1', assetName: 'Green Bond', deploymentId: 'd-1', txHash: '0xfeed', fromAddress: '0xold',
        toAddress: '0xthief', amount: 40, occurredAt: '2026-12-01T00:00:00Z', detectionReason: 'MIGRATING_WALLET',
        migrationId: 'm-1', status: 'OPEN', pauseOutcome: 'Pause submitted: t-1', openedAt: '2026-12-01T00:00:00Z',
        resolvedAt: null, resolution: null, ...patch,
    };
}

describe('KeyMigrationsComponent', () => {
    let service: Record<string, ReturnType<typeof vi.fn>>;
    let toast: ReturnType<typeof vi.fn>;

    function create(options: {
        migrations?: KeyMigration[]; cases?: RegisterDivergenceCase[]; roles?: string[]; dialog?: unknown;
    } = {}) {
        const roles = options.roles ?? ['REGISTRY_ADMIN'];
        service = {
            list: vi.fn(() => of(options.migrations ?? [migration()])),
            divergences: vi.fn(() => of(options.cases ?? [])),
            request: vi.fn(() => of(migration())),
            verifyIdentity: vi.fn(() => of(migration())),
            freeze: vi.fn(() => of(migration())),
            execute: vi.fn(() => of(migration())),
            recordTransfer: vi.fn(() => of(migration())),
            refresh: vi.fn(() => of(migration())),
            reject: vi.fn(() => of(migration())),
            resolveDivergence: vi.fn(() => of(divergence())),
        };
        toast = vi.fn();
        TestBed.configureTestingModule({
            imports: [KeyMigrationsComponent],
            providers: [
                { provide: KeyMigrationService, useValue: service },
                { provide: AuthService, useValue: { hasRole: (role: string) => roles.includes(role) } },
                { provide: MatSnackBar, useValue: { open: toast } },
            ],
        });
        TestBed.overrideProvider(MatSnackBar, { useValue: { open: toast } });
        if (options.dialog) {
            TestBed.overrideProvider(MatDialog, { useValue: options.dialog });
        }
        const fixture = TestBed.createComponent(KeyMigrationsComponent);
        fixture.detectChanges();
        return fixture;
    }

    const text = (fixture: { nativeElement: unknown }) => (fixture.nativeElement as HTMLElement).textContent ?? '';

    afterEach(() => TestBed.resetTestingModule());
    beforeEach(() => vi.clearAllMocks());

    it('shows each migration with its positions, its identity check and what the old wallet keeps', () => {
        const page = text(create());

        expect(page).toContain('Example AG');
        expect(page).toContain('Waiting for approval');
        expect(page).toContain('In person with an identity document');
        expect(page).toContain('file 7');
        expect(page).toContain('token administrator grant');
        expect(page).toContain('Forced transfer');
        expect(page).toContain('Move positions');
    });

    it('lists the movements the registry did not make, open ones counted', () => {
        const fixture = create({ cases: [divergence(), divergence({ id: 'c-2', status: 'RESOLVED', resolution: 'ours' })] });

        expect(fixture.componentInstance.openCases()).toBe(1);
        expect(text(fixture)).toContain('1 open');
        expect(text(fixture)).toContain('0xthief');
        expect(text(fixture)).toContain('Pause submitted: t-1');
    });

    it('offers an auditor nothing to do, and a compliance officer no transfers', () => {
        const auditor = create({ roles: ['AUDIT'], cases: [divergence()] });
        expect(auditor.nativeElement.querySelectorAll('button').length).toBe(0);
        TestBed.resetTestingModule();

        const officer = text(create({ roles: ['COMPLIANCE_OFFICER'] }));
        expect(officer).toContain('Reject');
        expect(officer).not.toContain('Move positions');
        expect(officer).not.toContain('Freeze old wallet');
        expect(officer).not.toContain('New request');
    });

    it('does not offer to reject once units have been sent', () => {
        const sent = migration({ status: 'IN_PROGRESS', items: [item({ status: 'SUBMITTED' })] });
        const fixture = create({ migrations: [sent] });

        expect(fixture.componentInstance.rejectable(sent)).toBe(false);
        expect(fixture.componentInstance.recordable(sent, sent.items[0])).toBe(true);
        expect(text(fixture)).toContain('Send what is due');
    });

    it('moves the positions only with dual control bound to the request', () => {
        const spy = stepUpDialogSpy();
        const fixture = create({ dialog: spy.dialog });

        fixture.componentInstance.execute(migration());

        expect(spy.stepUps[0]).toMatchObject({
            requireDualControl: true, action: 'HOLDER_KEY_MIGRATION',
            target: 'POST /api/v1/holder-key-migrations/m-1/execute',
        });
        expect(service['execute']).toHaveBeenCalledWith('m-1', TOKENS);
    });

    it('records the identity check with a step-up', () => {
        const check = { method: 'VIDEO_IDENTIFICATION', evidence: 'recording 3' };
        const spy = stepUpDialogSpy(check);
        const fixture = create({ dialog: spy.dialog });

        fixture.componentInstance.verifyIdentity(migration({ status: 'REQUESTED' }));

        expect(spy.stepUps[0]).toMatchObject({ requireDualControl: false, targetBody: check });
        expect(service['verifyIdentity']).toHaveBeenCalledWith('m-1', check, 'su');
    });

    it('records a manual transfer, rejects and resolves with what was typed', () => {
        const body = { txHash: '0xabc', statement: undefined };
        const spy = stepUpDialogSpy(body);
        create({ dialog: spy.dialog }).componentInstance.recordTransfer(migration(), item({ mode: 'MANUAL' }));
        expect(service['recordTransfer']).toHaveBeenCalledWith('m-1', 'i-1', body, TOKENS);
        TestBed.resetTestingModule();

        const typed = stepUpDialogSpy('not the holder');
        const component = create({ dialog: typed.dialog }).componentInstance;
        component.reject(migration());
        component.resolve(divergence());

        expect(service['reject']).toHaveBeenCalledWith('m-1', 'not the holder', 'su');
        expect(service['resolveDivergence']).toHaveBeenCalledWith('c-1', 'not the holder', 'su');
    });

    it('does not call a freeze or a transfer the chain refused a success', () => {
        const fixture = create({ dialog: stepUpDialogSpy().dialog });
        const refused = migration({ items: [item({ note: 'Transfer not sent: execution reverted' })] });
        service['freeze'].mockReturnValue(of(refused));
        service['execute'].mockReturnValue(of(refused));

        fixture.componentInstance.freeze(migration());
        fixture.componentInstance.execute(migration());

        expect(toast).toHaveBeenNthCalledWith(1, 'Not every position was frozen: see the notes', 'OK', { duration: 6000 });
        expect(toast).toHaveBeenNthCalledWith(2, 'Not everything was sent: see the notes', 'OK', { duration: 6000 });
    });

    it('says sent only when something was sent', () => {
        const fixture = create({ dialog: stepUpDialogSpy().dialog });
        service['freeze'].mockReturnValue(of(migration({ items: [item({ frozen: true })] })));
        service['execute'].mockReturnValueOnce(of(migration({ items: [item({ status: 'SUBMITTED' })] })))
            .mockReturnValueOnce(of(migration({ items: [item({ mode: 'MANUAL' })] })));

        fixture.componentInstance.freeze(migration());
        fixture.componentInstance.execute(migration());
        fixture.componentInstance.execute(migration());

        expect(toast.mock.calls.map(call => call[0]))
            .toEqual(['Freeze sent', 'Sent', 'Approved: nothing has been sent by the registry']);
    });

    it('shows the server refusal and reads the lists again', () => {
        const fixture = create();
        service['freeze'].mockReturnValue(throwError(() => ({ error: { message: 'The wallet is blocked' } })));

        fixture.componentInstance.freeze(migration());

        expect(toast).toHaveBeenCalledWith('The wallet is blocked', 'OK', { duration: 8000 });
        expect(service['list']).toHaveBeenCalledTimes(2);
    });
});
