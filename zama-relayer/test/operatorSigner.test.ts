import { describe, expect, it } from 'vitest';
import { loadOperatorAccount } from '../src/operatorSigner.js';
import { loadConfig } from '../src/config.js';
import { baseEnv, wrappedOperatorKey } from './helpers/env.js';

const TEST_KEY = `0x${'ab'.repeat(32)}` as const;

describe('operatorSigner', () => {
  it('throws a clear error when no operator decrypt key is configured', () => {
    expect(() => loadOperatorAccount(loadConfig(baseEnv()))).toThrow(/OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED/);
  });

  it('derives a real viem account from the wrapped key', () => {
    const account = loadOperatorAccount(loadConfig(baseEnv(wrappedOperatorKey(TEST_KEY))));
    expect(account.address).toMatch(/^0x[0-9a-fA-F]{40}$/);
  });
});
