import request from 'supertest';
import { beforeEach, describe, expect, it, vi, type MockedFunction } from 'vitest';
import { loadConfig } from '../src/config.js';
import { createServer } from '../src/server.js';
import { getFheSdk } from '../src/fheSdk.js';
import { loadOperatorAccount } from '../src/operatorSigner.js';
import { API_KEY, baseEnv, wrappedOperatorKey } from './helpers/env.js';

vi.mock('../src/fheSdk.js');
vi.mock('../src/operatorSigner.js');

const mockedGetFheSdk = getFheSdk as MockedFunction<typeof getFheSdk>;
const mockedLoadOperatorAccount = loadOperatorAccount as MockedFunction<typeof loadOperatorAccount>;

const AUTH_HEADER = `Bearer ${API_KEY}`;

describe('POST /v1/operator-decrypt', () => {
  const config = loadConfig(baseEnv(wrappedOperatorKey()));

  beforeEach(() => {
    mockedLoadOperatorAccount.mockReturnValue({ address: '0xOperatorViewer' } as never);
  });

  const stubDecrypt = (result: Record<string, unknown>) => {
    const decryptValues = vi.fn().mockResolvedValue(result);
    mockedGetFheSdk.mockReturnValue({ decryption: { decryptValues } } as never);
    return decryptValues;
  };

  const post = (body: Record<string, unknown>) =>
    request(createServer(config)).post('/v1/operator-decrypt').set('Authorization', AUTH_HEADER).send(body);

  it('decrypts one handle of one contract', async () => {
    const decryptValues = stubDecrypt({ '0xaabb': 777n });

    const res = await post({ ciphertextHandle: '0xaabb', contractAddress: '0xContract' });

    expect(res.status).toBe(200);
    expect(res.body).toEqual({ cleartext: '777' });
    expect(decryptValues).toHaveBeenCalledWith([{ encryptedValue: '0xaabb', contractAddress: '0xContract' }]);
  });

  it('rejects a missing field', async () => {
    const res = await post({ ciphertextHandle: '0xaabb' });
    expect(res.status).toBe(400);
  });

  it('surfaces an unconfigured operator key as a clear error before touching the SDK', async () => {
    mockedLoadOperatorAccount.mockImplementation(() => {
      throw new Error('OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED is not configured');
    });
    const res = await post({ ciphertextHandle: '0xaabb', contractAddress: '0xContract' });
    expect(res.status).toBe(502);
    expect(res.body.error).toMatch(/not configured/);
  });

  it('surfaces a non-bigint result as an error', async () => {
    stubDecrypt({ '0xaabb': '0xnotabigint' });
    const res = await post({ ciphertextHandle: '0xaabb', contractAddress: '0xContract' });
    expect(res.status).toBe(502);
  });

  // ── Shared-secret auth ────────────────────────────────────────────────
  it('rejects a request with no Authorization header', async () => {
    const res = await request(createServer(config))
      .post('/v1/operator-decrypt')
      .send({ ciphertextHandle: '0xaabb', contractAddress: '0xContract' });
    expect(res.status).toBe(401);
  });
});
