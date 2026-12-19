import { describe, expect, it, vi } from 'vitest';
import { loadConfig } from '../src/config.js';
import { API_KEY, MASTER_KEY, OPERATOR_KEY, RPC_URL, baseEnv, wrappedOperatorKey } from './helpers/env.js';

const STRONG_API_KEY = 'x'.repeat(40);
const withApiKey = baseEnv;

describe('loadConfig', () => {
  it('defaults to the sepolia preset with sensible defaults', () => {
    const config = loadConfig(withApiKey());
    expect(config.preset).toBe('sepolia');
    expect(config.port).toBe(3001);
    expect(config.chainId).toBe(11155111);
    expect(config.operatorDecryptDurationDays).toBe(365);
    expect(config.operatorDecryptPrivateKey).toBeUndefined();
  });

  it('rejects an unknown ZAMA_CONFIG_PRESET value', () => {
    expect(() => loadConfig(withApiKey({ ZAMA_CONFIG_PRESET: 'mainnet-legacy' })))
      .toThrow(/must be one of sepolia, mainnet, polygon, polygon-amoy, custom/);
  });

  it('requires an explicit RPC endpoint for every preset', () => {
    expect(() => loadConfig({ RELAYER_API_KEY: API_KEY })).toThrow(/NETWORK_RPC_URL/);
  });

  it('requires the full custom.* block when preset=custom', () => {
    expect(() => loadConfig(withApiKey({ ZAMA_CONFIG_PRESET: 'custom' }))).toThrow(/RELAYER_URL/);
  });

  it('builds a complete custom config when all env vars are present', () => {
    const env = withApiKey({
      ZAMA_CONFIG_PRESET: 'custom',
      CHAIN_ID: '1',
      RELAYER_URL: 'https://relayer.example.com',
      GATEWAY_CHAIN_ID: '10901',
      ACL_CONTRACT_ADDRESS: '0xacl',
      KMS_CONTRACT_ADDRESS: '0xkms',
      INPUT_VERIFIER_CONTRACT_ADDRESS: '0xiv',
      VERIFYING_CONTRACT_ADDRESS_DECRYPTION: '0xvcd',
      VERIFYING_CONTRACT_ADDRESS_INPUT_VERIFICATION: '0xvciv',
    });
    const config = loadConfig(env);
    expect(config.chainId).toBe(1);
    expect(config.networkUrl).toBe(RPC_URL);
    expect(config.custom).toEqual({
      relayerUrl: 'https://relayer.example.com',
      gatewayChainId: 10901,
      aclContractAddress: '0xacl',
      kmsContractAddress: '0xkms',
      inputVerifierContractAddress: '0xiv',
      verifyingContractAddressDecryption: '0xvcd',
      verifyingContractAddressInputVerification: '0xvciv',
    });
  });

  it('refuses the removed plaintext operator key instead of ignoring it', () => {
    expect(() => loadConfig(withApiKey({ OPERATOR_DECRYPT_PRIVATE_KEY: OPERATOR_KEY })))
      .toThrow(/no longer accepted/);
  });

  it('treats a blank wrapped operator key as unset', () => {
    const config = loadConfig(withApiKey({ OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED: '  ' }));
    expect(config.operatorDecryptPrivateKey).toBeUndefined();
  });

  // ── Envelope-encrypted operator-decrypt key ───────────────────────────
  describe('OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED', () => {
    it('unwraps and resolves the operator decrypt private key', () => {
      const config = loadConfig(withApiKey(wrappedOperatorKey()));
      expect(config.operatorDecryptPrivateKey).toBe(OPERATOR_KEY);
    });

    it('requires RELAYER_KEK_MASTER_KEY when the wrapped key is set', () => {
      const { OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED } = wrappedOperatorKey();
      expect(() => loadConfig(withApiKey({ OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED })))
        .toThrow(/RELAYER_KEK_MASTER_KEY/);
    });

    it('fails loudly when unwrapped with the wrong master key', () => {
      expect(() => loadConfig(withApiKey({ ...wrappedOperatorKey(), RELAYER_KEK_MASTER_KEY: 'wrong-master-key' })))
        .toThrow(/Failed to unwrap/);
    });

    it('rejects a wrapped value that is not a 32-byte key', () => {
      expect(() => loadConfig(withApiKey(wrappedOperatorKey('0x1234', MASTER_KEY))))
        .toThrow(/did not unwrap to a 32-byte hex private key/);
    });
  });

  // ── RELAYER_API_KEY is required ───────────────────────────────────────
  it('requires RELAYER_API_KEY to be set', () => {
    expect(() => loadConfig({ NETWORK_RPC_URL: RPC_URL })).toThrow(/RELAYER_API_KEY/);
  });

  it('parses RELAYER_API_KEY onto config.apiKey', () => {
    const config = loadConfig(baseEnv());
    expect(config.apiKey).toBe(API_KEY);
  });

  describe('RELAYER_PRODUCTION_MODE', () => {
    const wrappedEnv = () => wrappedOperatorKey();
    const prod = (extra: Record<string, string | undefined> = {}) =>
      withApiKey({ RELAYER_API_KEY: STRONG_API_KEY, RELAYER_PRODUCTION_MODE: 'true', OPERATOR_DECRYPT_DURATION_DAYS: '30', ...extra });

    it('refuses the ENV_VAR KEK provider unless explicitly allowed', () => {
      expect(() => loadConfig(prod(wrappedEnv()))).toThrow(/refuses the ENV_VAR KEK provider/);
    });

    it('accepts the env KEK with RELAYER_ALLOW_ENV_KEK=true and logs a warning', () => {
      const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
      const config = loadConfig(prod({ ...wrappedEnv(), RELAYER_ALLOW_ENV_KEK: 'true' }));
      expect(config.operatorDecryptPrivateKey).toBe(OPERATOR_KEY);
      expect(warn).toHaveBeenCalledWith(expect.stringContaining('RELAYER_ALLOW_ENV_KEK'));
      warn.mockRestore();
    });

    it('refuses a short RELAYER_API_KEY', () => {
      expect(() => loadConfig(prod({ RELAYER_API_KEY: 'short', ...wrappedEnv() })))
        .toThrow(/RELAYER_API_KEY to be at least 32 bytes/);
    });

    it('requires an explicit OPERATOR_DECRYPT_DURATION_DAYS', () => {
      expect(() => loadConfig(withApiKey({ RELAYER_PRODUCTION_MODE: 'true' })))
        .toThrow(/OPERATOR_DECRYPT_DURATION_DAYS/);
    });

    it('a KMS provider is a stub that throws "not configured"', () => {
      let error: Error | undefined;
      try {
        loadConfig(prod({ ...wrappedEnv(), RELAYER_KEK_PROVIDER: 'AWS_KMS' }));
      } catch (e) {
        error = e as Error;
      }
      expect((error?.cause as Error).message).toMatch(/AWS_KMS is not configured/);
    });

    it('does not touch non-production behaviour (NODE_ENV=production alone is not the switch)', () => {
      const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
      const config = loadConfig(withApiKey({ NODE_ENV: 'production', ...wrappedEnv() }));
      expect(config.operatorDecryptPrivateKey).toBe(OPERATOR_KEY);
      expect(config.operatorDecryptDurationDays).toBe(365);
      warn.mockRestore();
    });
  });

  describe('numeric settings', () => {
    it.each([
      ['PORT', 'abc'], ['PORT', '0'], ['PORT', '70000'], ['PORT', '30.5'],
      ['CHAIN_ID', '-1'], ['CHAIN_ID', 'sepolia'],
      ['OPERATOR_DECRYPT_DURATION_DAYS', '0'], ['OPERATOR_DECRYPT_DURATION_DAYS', '366'],
      ['OPERATOR_DECRYPT_DURATION_DAYS', 'forever'],
    ])('rejects %s=%s instead of carrying a NaN or a nonsense value into the signed request', (name, value) => {
      expect(() => loadConfig(withApiKey({ [name]: value }))).toThrow(new RegExp(`${name} must be an integer`));
    });

    it('accepts the documented bounds', () => {
      const config = loadConfig(withApiKey({ PORT: '65535', OPERATOR_DECRYPT_DURATION_DAYS: '1' }));
      expect(config.port).toBe(65535);
      expect(config.operatorDecryptDurationDays).toBe(1);
    });

    it('rejects a missing or malformed GATEWAY_CHAIN_ID for the custom preset', () => {
      const custom = {
        ZAMA_CONFIG_PRESET: 'custom', RELAYER_URL: 'http://relayer',
        ACL_CONTRACT_ADDRESS: '0x1', KMS_CONTRACT_ADDRESS: '0x2', INPUT_VERIFIER_CONTRACT_ADDRESS: '0x3',
        VERIFYING_CONTRACT_ADDRESS_DECRYPTION: '0x4', VERIFYING_CONTRACT_ADDRESS_INPUT_VERIFICATION: '0x5',
      };
      expect(() => loadConfig(withApiKey({ ...custom }))).toThrow(/GATEWAY_CHAIN_ID must be an integer/);
      expect(() => loadConfig(withApiKey({ ...custom, GATEWAY_CHAIN_ID: 'x' }))).toThrow(/GATEWAY_CHAIN_ID must be an integer/);
      expect(loadConfig(withApiKey({ ...custom, GATEWAY_CHAIN_ID: '54321' })).custom?.gatewayChainId).toBe(54321);
    });
  });
});
