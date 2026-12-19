import { describe, expect, it } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { CryptoAlarmBannerComponent, CryptoStatus } from '@registerwerk/ui';

const OK: CryptoStatus = {
    level: 'OK', brokenAlgorithms: [], deprecatedAlgorithms: ['rsa-2048'], breakGlass: [], blockedChains: [],
};

function render(status: CryptoStatus | undefined): string {
    const fixture = TestBed.createComponent(CryptoAlarmBannerComponent);
    fixture.componentRef.setInput('status', status);
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent?.replace(/\s+/g, ' ').trim() ?? '';
}

describe('CryptoAlarmBannerComponent', () => {
    it('shows nothing before the first answer and while nothing is broken', () => {
        expect(render(undefined)).toBe('');
        expect(render(OK)).toBe('');
    });

    it('tells a customer which algorithm is distrusted and what to do', () => {
        const text = render({ ...OK, level: 'BROKEN', brokenAlgorithms: ['ecdsa-secp256k1'] });

        expect(text).toContain('Signature algorithm declared broken: ecdsa-secp256k1.');
        expect(text).toContain('Ask your registry operator');
        expect(text).not.toContain('Affected chains');
    });

    it('tells staff the affected chains, once each, and the open windows', () => {
        const text = render({
            ...OK, level: 'BROKEN', brokenAlgorithms: ['ecdsa-secp256k1'],
            breakGlass: [{ algorithm: 'ecdsa-secp256k1', reason: 'freeze', expiresAt: '2026-12-01T01:00:00Z' }],
            blockedChains: ['EOA', 'SMART_ACCOUNT_4337'].map(accountModel => ({
                chainIdentifier: 'ETHEREUM_SEPOLIA', chainDisplayName: 'Ethereum Sepolia', accountModel,
                scheme: 'ecdsa-secp256k1', overridden: true,
            })),
        });

        expect(text).toContain('Affected chains: Ethereum Sepolia.');
        expect(text).toContain('Break-glass window open until');
        expect(text).toContain('(freeze)');
        expect(text).not.toContain('Ask your registry operator');
    });
});
