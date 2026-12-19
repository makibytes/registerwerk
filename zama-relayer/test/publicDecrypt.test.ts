import request from 'supertest';
import { describe, expect, it, vi, type MockedFunction } from 'vitest';
import { loadConfig } from '../src/config.js';
import { createServer } from '../src/server.js';
import { API_KEY, baseEnv } from './helpers/env.js';
import { getFheSdk } from '../src/fheSdk.js';

vi.mock('../src/fheSdk.js');

const mockedGetFheSdk = getFheSdk as MockedFunction<typeof getFheSdk>;
const AUTH_HEADER = `Bearer ${API_KEY}`;

describe('POST /v1/public-decrypt', () => {
  const config = loadConfig(baseEnv());

  it('decrypts a publicly-disclosed handle', async () => {
    const decryptPublicValues = vi.fn().mockResolvedValue({
      clearValues: { '0xhandle': 123456n },
      abiEncodedClearValues: '0x000000000000000000000000000000000000000000000000000000000001e240',
      decryptionProof: '0x01deadbeef',
    });
    mockedGetFheSdk.mockReturnValue({ decryption: { decryptPublicValues } } as never);

    const app = createServer(config);
    const res = await request(app).post('/v1/public-decrypt').set('Authorization', AUTH_HEADER).send({ ciphertextHandle: '0xhandle' });

    expect(res.status).toBe(200);
    expect(res.body).toEqual({
      cleartext: '123456',
      abiEncodedClearValues: '0x000000000000000000000000000000000000000000000000000000000001e240',
      decryptionProof: '0x01deadbeef',
    });
    expect(decryptPublicValues).toHaveBeenCalledWith(['0xhandle']);
  });

  it('rejects a missing ciphertextHandle', async () => {
    const app = createServer(config);
    const res = await request(app).post('/v1/public-decrypt').set('Authorization', AUTH_HEADER).send({});
    expect(res.status).toBe(400);
  });

  it('surfaces a non-bigint result as an error rather than guessing', async () => {
    const decryptPublicValues = vi.fn().mockResolvedValue({
      clearValues: { '0xhandle': true },
      abiEncodedClearValues: '0x',
      decryptionProof: '0x',
    });
    mockedGetFheSdk.mockReturnValue({ decryption: { decryptPublicValues } } as never);

    const app = createServer(config);
    const res = await request(app).post('/v1/public-decrypt').set('Authorization', AUTH_HEADER).send({ ciphertextHandle: '0xhandle' });
    expect(res.status).toBe(502);
  });

  it('surfaces an upstream failure as 502', async () => {
    mockedGetFheSdk.mockReturnValue({ decryption: { decryptPublicValues: vi.fn().mockRejectedValue(new Error('KMS down')) } } as never);
    const app = createServer(config);
    const res = await request(app).post('/v1/public-decrypt').set('Authorization', AUTH_HEADER).send({ ciphertextHandle: '0xhandle' });
    expect(res.status).toBe(502);
    expect(res.body.error).toMatch(/KMS down/);
  });

  // ── Shared-secret auth ────────────────────────────────────────────────
  it('rejects a request with no Authorization header', async () => {
    const app = createServer(config);
    const res = await request(app).post('/v1/public-decrypt').send({ ciphertextHandle: '0xhandle' });
    expect(res.status).toBe(401);
  });
});
