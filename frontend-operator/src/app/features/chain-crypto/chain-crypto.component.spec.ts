import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of, throwError } from 'rxjs';
import { CryptoStatus } from '@registerwerk/ui';
import { ChainCryptoService } from '../../core/api/chain-crypto.service';
import { CryptoStatusService } from '../../core/api/crypto-status.service';
import { AuthService } from '../../core/auth/auth.service';
import { AlgorithmOverride, ChainCapability } from '../../core/models';
import { stepUpDialogSpy, TOKENS } from '../../shared/components/step-up/step-up-test-helper';
import { ChainCryptoComponent } from './chain-crypto.component';

const BROKEN: CryptoStatus = {
    level: 'BROKEN', brokenAlgorithms: ['ecdsa-secp256k1'], deprecatedAlgorithms: [], breakGlass: [], blockedChains: [],
};

function capability(patch: Partial<ChainCapability> = {}): ChainCapability {
    return {
        id: 'c-1', chainConfigId: 'ch-1', chainIdentifier: 'ETHEREUM_SEPOLIA', chainDisplayName: 'Ethereum Sepolia',
        chainType: 'EVM', accountModel: 'EOA', scheme: 'ecdsa-secp256k1', quantumResistant: false, status: 'ACTIVE',
        schemeState: 'BROKEN', implemented: true, blocked: true, overridden: false, accountClassHash: null, note: null,
        updatedAt: '2026-12-01T00:00:00Z', ...patch,
    };
}

function window(patch: Partial<AlgorithmOverride> = {}): AlgorithmOverride {
    return {
        id: 'w-1', algorithm: 'ecdsa-secp256k1', reason: 'freeze', grantedBy: 'a', approvedBy: 'b',
        grantedAt: '2026-12-01T00:00:00Z', expiresAt: '2026-12-01T01:00:00Z', revokedAt: null, open: true, ...patch,
    };
}

describe('ChainCryptoComponent', () => {
    let service: Record<string, ReturnType<typeof vi.fn>>;
    let refresh: ReturnType<typeof vi.fn>;

    function create(options: { status?: CryptoStatus; windows?: AlgorithmOverride[]; roles?: string[]; dialog?: unknown }) {
        const roles = options.roles ?? ['REGISTRY_ADMIN'];
        service = {
            capabilities: vi.fn(() => of([capability(), capability({ id: 'c-2', scheme: 'ml-dsa-65', implemented: false,
                status: 'PLANNED', schemeState: 'RECOMMENDED', blocked: false })])),
            overrides: vi.fn(() => of(options.windows ?? [])),
            updateCapability: vi.fn(() => of(capability())),
            openBreakGlass: vi.fn(() => of(window())),
            closeBreakGlass: vi.fn(() => of(window({ open: false }))),
        };
        refresh = vi.fn();
        TestBed.configureTestingModule({
            imports: [ChainCryptoComponent],
            providers: [
                { provide: ChainCryptoService, useValue: service },
                { provide: CryptoStatusService, useValue: { status$: of(options.status ?? BROKEN), refresh } },
                { provide: AuthService, useValue: { hasRole: (role: string) => roles.includes(role) } },
                { provide: MatSnackBar, useValue: { open: vi.fn() } },
            ],
        });
        if (options.dialog) {
            TestBed.overrideProvider(MatDialog, { useValue: options.dialog });
        }
        const fixture = TestBed.createComponent(ChainCryptoComponent);
        fixture.detectChanges();
        return fixture;
    }

    afterEach(() => TestBed.resetTestingModule());
    beforeEach(() => vi.clearAllMocks());

    it('groups the capabilities by chain and says which pairs sign', () => {
        const fixture = create({});
        const component = fixture.componentInstance;

        expect(component.chains().map(c => [c.name, c.rows.length])).toEqual([['Ethereum Sepolia', 2]]);
        expect(component.chains()[0].rows.map(r => component.signing(r))).toEqual(['Refused', 'No adapter']);
        const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
        expect(text).toContain('Declared broken: ecdsa-secp256k1.');
        expect(text).toContain('Open break-glass window');
    });

    it('offers no break-glass while nothing is broken, and no editing to a compliance officer', () => {
        const fixture = create({
            status: { ...BROKEN, level: 'OK', brokenAlgorithms: [] }, roles: ['COMPLIANCE_OFFICER'],
        });
        const text = (fixture.nativeElement as HTMLElement).textContent ?? '';

        expect(text).toContain('No algorithm is declared broken.');
        expect(text).not.toContain('Open break-glass window');
        expect(fixture.componentInstance.canEdit).toBe(false);
    });

    it('does not offer a second window for an algorithm that has one open', () => {
        const fixture = create({ windows: [window()] });

        expect(fixture.componentInstance.openable()).toEqual([]);
    });

    it('opens a window after dual control bound to the exact request', () => {
        const grant = { algorithm: 'ecdsa-secp256k1', reason: 'freeze tokens', minutes: 30 };
        const spy = stepUpDialogSpy(grant);
        const fixture = create({ dialog: spy.dialog });

        fixture.componentInstance.openBreakGlass();

        expect(spy.stepUps[0]).toMatchObject({
            requireDualControl: true, action: 'CRYPTO_ALGORITHM_OVERRIDE',
            target: 'POST /api/v1/admin/crypto/algorithm-overrides', targetBody: grant,
        });
        expect(service['openBreakGlass']).toHaveBeenCalledWith(grant, TOKENS);
        expect(refresh).toHaveBeenCalled();
    });

    it('closes a window with a single step-up', () => {
        const spy = stepUpDialogSpy();
        const fixture = create({ windows: [window()], dialog: spy.dialog });

        fixture.componentInstance.closeBreakGlass(window());

        expect(spy.stepUps[0]).toMatchObject({
            requireDualControl: false, action: 'CRYPTO_ALGORITHM_OVERRIDE_REVOKE',
            target: 'DELETE /api/v1/admin/crypto/algorithm-overrides/w-1',
        });
        expect(service['closeBreakGlass']).toHaveBeenCalledWith('w-1', 'su');
    });

    it('saves a capability after step-up for that capability', () => {
        const update = { status: 'DISABLED', accountClassHash: null, note: null };
        const spy = stepUpDialogSpy(update);
        const fixture = create({ dialog: spy.dialog });

        fixture.componentInstance.edit(capability());

        expect(spy.stepUps[0]).toMatchObject({
            action: 'CHAIN_CAPABILITY_UPDATE', target: 'PUT /api/v1/admin/chain-capabilities/c-1', targetBody: update,
        });
        expect(service['updateCapability']).toHaveBeenCalledWith('c-1', update, 'su');
    });

    it('offers a retry when the lists cannot be read', () => {
        const fixture = create({});
        service['capabilities'].mockReturnValue(throwError(() => new Error('down')));

        fixture.componentInstance.load();
        fixture.detectChanges();

        expect((fixture.nativeElement as HTMLElement).textContent).toContain('could not be loaded');
    });
});
