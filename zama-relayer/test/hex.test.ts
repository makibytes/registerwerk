import { describe, expect, it } from 'vitest';
import { fromHex } from '../src/hex.js';

describe('fromHex', () => {
  it('parses 0x-prefixed and bare hex', () => {
    const bytes = new Uint8Array([0xde, 0xad, 0xbe, 0xef]);
    expect(fromHex('0xdeadbeef')).toEqual(bytes);
    expect(fromHex('deadbeef')).toEqual(bytes);
  });
});
