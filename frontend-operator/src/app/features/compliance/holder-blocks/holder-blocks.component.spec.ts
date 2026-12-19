import { describe, expect, it } from 'vitest';
import { freezeSummary } from './holder-blocks.component';
import { HolderBlockFreeze } from '../../../core/models';

describe('freezeSummary', () => {
    const freeze = (status: HolderBlockFreeze['status']) => ({ status }) as HolderBlockFreeze;

    it('says so when nothing was sent to a chain', () => {
        expect(freezeSummary([])).toBe('No chain freeze');
    });

    it('counts what is confirmed out of all deployments', () => {
        expect(freezeSummary([freeze('CONFIRMED'), freeze('SUBMITTED')])).toBe('1 of 2 confirmed');
    });

    it('names what needs a person', () => {
        expect(freezeSummary([freeze('CONFIRMED'), freeze('FAILED'), freeze('UNSUPPORTED_ON_CHAIN')]))
            .toBe('1 of 3 confirmed, 1 failed, 1 not supported');
    });
});
