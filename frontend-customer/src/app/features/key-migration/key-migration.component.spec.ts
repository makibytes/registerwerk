import { afterEach, describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { KeyMigrationService } from '../../core/api/key-migration.service';
import { AuthService } from '../../core/auth/auth.service';
import { KeyMigration } from '../../core/models';
import { WalletService } from '../../core/wallet/wallet.service';
import { KeyMigrationComponent } from './key-migration.component';

const OLD = '0x' + 'a'.repeat(40);
const NEW = '0x' + 'b'.repeat(40);

function request(patch: Partial<KeyMigration> = {}): KeyMigration {
    return {
        id: 'm-1', oldWalletAddress: OLD, newWalletAddress: NEW, reason: 'lost', status: 'REQUESTED',
        requestedAt: '2026-12-01T00:00:00Z', completedAt: null, closedReason: null, warnings: [],
        items: [{ id: 'i-1', assetName: 'Green Bond', isin: null, chain: 'ETHEREUM', status: 'PENDING', amount: 100, frozen: true }],
        ...patch,
    };
}

describe('KeyMigrationComponent', () => {
    let service: Record<string, ReturnType<typeof vi.fn>>;
    let wallet: Record<string, unknown>;

    function create(options: { requests?: KeyMigration[]; readOnly?: boolean; signer?: string } = {}) {
        service = {
            wallets: vi.fn(() => of([{ walletAddress: OLD, positions: [{ assetId: 'a-1', assetName: 'Green Bond', nominalAmount: 100 }] }])),
            mine: vi.fn(() => of(options.requests ?? [])),
            message: vi.fn(() => of({ message: 'sign me' })),
            request: vi.fn(() => of(request())),
            cancel: vi.fn(() => of(request({ status: 'CANCELLED' }))),
        };
        wallet = {
            isAvailable: true,
            address: () => options.signer ?? NEW,
            connect: vi.fn(),
            signMessage: vi.fn(() => Promise.resolve('0xsigned')),
        };
        TestBed.configureTestingModule({
            imports: [KeyMigrationComponent],
            providers: [
                provideRouter([]),
                { provide: KeyMigrationService, useValue: service },
                { provide: WalletService, useValue: wallet },
                { provide: AuthService, useValue: { isImpersonationReadOnly: () => !!options.readOnly } },
            ],
        });
        const fixture = TestBed.createComponent(KeyMigrationComponent);
        fixture.detectChanges();
        return fixture;
    }

    const text = (fixture: { nativeElement: unknown }) => (fixture.nativeElement as HTMLElement).textContent ?? '';
    const settle = () => new Promise(resolve => setTimeout(resolve));

    afterEach(() => TestBed.resetTestingModule());

    it('shows the wallets with their positions and offers to move them', () => {
        const page = text(create());

        expect(page).toContain(OLD);
        expect(page).toContain('Green Bond: 100 units');
        expect(page).toContain('Move this wallet');
    });

    it('asks for a signature of an EVM wallet only', () => {
        const component = create().componentInstance;
        component.start(OLD);
        component.reason = 'lost';

        component.newWallet = NEW;
        expect(component.needsSignature()).toBe(true);
        expect(component.valid()).toBe(false);
        component.newWallet = 'GABCDEFGHIJKLMNOPQRSTUVWXYZ234567GABCDEFGHIJKLMNOPQRSTUV';
        expect(component.valid()).toBe(true);
    });

    it('signs the text with the new wallet and sends the request', async () => {
        const fixture = create();
        const component = fixture.componentInstance;
        component.start(OLD);
        component.newWallet = NEW;
        component.reason = 'key lost';

        component.sign();
        await settle();
        component.submit();
        fixture.detectChanges();

        expect(wallet['signMessage']).toHaveBeenCalledWith('sign me');
        expect(service['request']).toHaveBeenCalledWith(
            { oldWalletAddress: OLD, newWalletAddress: NEW, reason: 'key lost', signature: '0xsigned' });
        expect(text(fixture)).toContain('Your request has been sent');
    });

    it('does not sign with a wallet other than the new one', async () => {
        const component = create({ signer: OLD }).componentInstance;
        component.start(OLD);
        component.newWallet = NEW;

        component.sign();
        await settle();

        expect(wallet['signMessage']).not.toHaveBeenCalled();
        expect(component.error()).toContain('Switch it to the new wallet');
    });

    it('shows why a request was refused', () => {
        const component = create().componentInstance;
        service['request'].mockReturnValue(throwError(() => ({ error: { message: 'The new wallet is registered to another holder' } })));
        component.start(OLD);
        component.newWallet = 'So1anaWa11etAddressWithoutSignature1111111';
        component.reason = 'lost';

        component.submit();

        expect(component.error()).toContain('registered to another holder');
    });

    it('offers to withdraw an open request, and no second one for that wallet', () => {
        const fixture = create({ requests: [request()] });
        const page = text(fixture);

        expect(page).toContain('Waiting for your identity check');
        expect(page).toContain('A request for this wallet is open.');
        expect(page).not.toContain('Move this wallet');

        fixture.componentInstance.withdraw(request());
        expect(service['cancel']).toHaveBeenCalledWith('m-1', 'Withdrawn by the holder');
    });

    it('offers no action in a read-only support session', () => {
        const page = text(create({ requests: [request()], readOnly: true }));

        expect(page).not.toContain('Withdraw');
        expect(page).not.toContain('Move this wallet');
    });
});
