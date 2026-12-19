import request from 'supertest';
import { describe, expect, it, vi, type MockedFunction } from 'vitest';
import { loadConfig } from '../src/config.js';
import { createServer } from '../src/server.js';
import { API_KEY, baseEnv } from './helpers/env.js';
import { getFheSdk } from '../src/fheSdk.js';

vi.mock('../src/fheSdk.js');

const mockedGetFheSdk = getFheSdk as MockedFunction<typeof getFheSdk>;
const AUTH_HEADER = `Bearer ${API_KEY}`;

describe('POST /v1/encrypt-input', () => {
  const config = loadConfig(baseEnv());

  it('encrypts a valid euint64 value and returns the handle and input proof', async () => {
    const encrypt = vi.fn().mockResolvedValue({ encryptedValues: ['0xaabb'], inputProof: '0xccddee' });
    mockedGetFheSdk.mockReturnValue({ encrypt } as never);

    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input').set('Authorization', AUTH_HEADER)
      .send({ contractAddress: '0xContract', userAddress: '0xUser', value: '42' });

    expect(res.status).toBe(200);
    expect(res.body).toEqual({ ciphertextHandle: '0xaabb', inputProof: '0xccddee' });
    expect(encrypt).toHaveBeenCalledWith({
      values: [{ type: 'euint64', value: 42n }],
      contractAddress: '0xContract',
      userAddress: '0xUser',
    });
  });

  it('rejects a missing field', async () => {
    const app = createServer(config);
    const res = await request(app).post('/v1/encrypt-input').set('Authorization', AUTH_HEADER).send({ contractAddress: '0xC' });
    expect(res.status).toBe(400);
  });

  it('rejects a non-integer value', async () => {
    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input').set('Authorization', AUTH_HEADER)
      .send({ contractAddress: '0xC', userAddress: '0xU', value: 'not-a-number' });
    expect(res.status).toBe(400);
  });

  it('rejects a value that overflows uint64', async () => {
    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input').set('Authorization', AUTH_HEADER)
      .send({ contractAddress: '0xC', userAddress: '0xU', value: (2n ** 64n).toString() });
    expect(res.status).toBe(400);
  });

  it('rejects a negative value', async () => {
    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input').set('Authorization', AUTH_HEADER)
      .send({ contractAddress: '0xC', userAddress: '0xU', value: '-1' });
    expect(res.status).toBe(400);
  });

  it('surfaces an upstream relayer failure as 502, not a silent fallback', async () => {
    mockedGetFheSdk.mockReturnValue({ encrypt: vi.fn().mockRejectedValue(new Error('relayer unreachable')) } as never);
    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input').set('Authorization', AUTH_HEADER)
      .send({ contractAddress: '0xC', userAddress: '0xU', value: '1' });
    expect(res.status).toBe(502);
    expect(res.body.error).toMatch(/relayer unreachable/);
  });

  // ── Shared-secret auth ────────────────────────────────────────────────
  it('rejects a request with no Authorization header', async () => {
    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input')
      .send({ contractAddress: '0xC', userAddress: '0xU', value: '1' });
    expect(res.status).toBe(401);
  });

  it('rejects a request with the wrong API key', async () => {
    const app = createServer(config);
    const res = await request(app)
      .post('/v1/encrypt-input')
      .set('Authorization', 'Bearer wrong-key')
      .send({ contractAddress: '0xC', userAddress: '0xU', value: '1' });
    expect(res.status).toBe(401);
  });
});
