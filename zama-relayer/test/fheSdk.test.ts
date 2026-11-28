import { afterEach, describe, expect, it } from 'vitest';
import { loadConfig } from '../src/config.js';
import { _resetFheSdkCacheForTests, fheChain, getFheSdk } from '../src/fheSdk.js';
import { RPC_URL, baseEnv, wrappedOperatorKey } from './helpers/env.js';

afterEach(() => _resetFheSdkCacheForTests());

describe('fheSdk', () => {
  it('uses the Zama chain preset with the configured RPC endpoint', () => {
    const chain = fheChain(loadConfig(baseEnv()));
    expect(chain.id).toBe(11155111);
    expect(chain.network).toBe(RPC_URL);
    expect(chain.relayerUrl).toBe('https://relayer.testnet.zama.org');
    expect(fheChain(loadConfig(baseEnv({ ZAMA_CONFIG_PRESET: 'polygon' }))).id).toBe(137);
  });

  it('passes a relayer API key as header authentication', () => {
    const chain = fheChain(loadConfig(baseEnv({ FHE_RELAYER_API_KEY: 'k' })));
    expect(chain.auth).toEqual({ __type: 'ApiKeyHeader', value: 'k' });
  });

  it('builds the SDK without a signer when no operator key is configured, and caches it', () => {
    const sdk = getFheSdk(loadConfig(baseEnv()));
    expect(sdk.signer).toBeUndefined();
    expect(getFheSdk(loadConfig(baseEnv()))).toBe(sdk);
  });

  it('signs decryption permits with the operator key when one is configured', () => {
    const sdk = getFheSdk(loadConfig(baseEnv(wrappedOperatorKey())));
    expect(sdk.signer).toBeDefined();
  });
});
