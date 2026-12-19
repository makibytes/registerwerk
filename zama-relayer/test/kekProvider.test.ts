import { createCipheriv, createDecipheriv, createHash, hkdfSync, randomBytes } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { EnvVarKekProvider, KEK_HKDF_INFO, KEK_HKDF_SALT } from '../src/kekProvider.js';

/** What the format 1 provider wrote: `iv || ciphertext || tag` under SHA-256(masterKey), no AAD. */
function legacyWrap(masterKey: string, plaintext: Buffer): Buffer {
  const key = createHash('sha256').update(masterKey, 'utf8').digest();
  const iv = randomBytes(12);
  const cipher = createCipheriv('aes-256-gcm', key, iv);
  const ciphertext = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  return Buffer.concat([iv, ciphertext, cipher.getAuthTag()]);
}

describe('EnvVarKekProvider', () => {
  it('round-trips an arbitrary plaintext', () => {
    const provider = new EnvVarKekProvider('master-key-1');
    const plaintext = Buffer.from(`0x${'ab'.repeat(32)}`, 'utf8');

    const wrapped = provider.wrap(plaintext);
    expect(wrapped.equals(plaintext)).toBe(false);
    expect(provider.unwrap(wrapped).equals(plaintext)).toBe(true);
  });

  it('produces a different ciphertext each time (random IV per wrap)', () => {
    const provider = new EnvVarKekProvider('master-key-1');
    const plaintext = Buffer.from('same input', 'utf8');

    const a = provider.wrap(plaintext);
    const b = provider.wrap(plaintext);

    expect(a.equals(b)).toBe(false);
    expect(provider.unwrap(a).equals(plaintext)).toBe(true);
    expect(provider.unwrap(b).equals(plaintext)).toBe(true);
  });

  it('fails to unwrap with the wrong master key', () => {
    const wrapped = new EnvVarKekProvider('correct-key').wrap(Buffer.from('secret', 'utf8'));

    expect(() => new EnvVarKekProvider('wrong-key').unwrap(wrapped)).toThrow();
  });

  it('fails to unwrap a tampered ciphertext (GCM authentication)', () => {
    const provider = new EnvVarKekProvider('master-key-1');
    const wrapped = provider.wrap(Buffer.from('secret', 'utf8'));
    wrapped[wrapped.length - 1] ^= 0xff;

    expect(() => provider.unwrap(wrapped)).toThrow();
  });

  it('rejects a wrapped value too short to contain an IV and tag', () => {
    const provider = new EnvVarKekProvider('master-key-1');

    expect(() => provider.unwrap(Buffer.from([1, 2, 3]))).toThrow(/too short/);
  });

  it('writes format 2: RWK2, the AEAD code, then iv, ciphertext and tag', () => {
    const wrapped = new EnvVarKekProvider('master-key-1').wrap(Buffer.from('secret', 'utf8'));

    expect(wrapped.subarray(0, 4).toString('ascii')).toBe('RWK2');
    expect(wrapped.readUInt16BE(4)).toBe(0x3001);
    expect(wrapped.length).toBe(4 + 2 + 12 + 'secret'.length + 16);
  });

  it('binds the header as AAD: changing the AEAD code makes the value fail instead of switch ciphers', () => {
    const provider = new EnvVarKekProvider('master-key-1');
    const wrapped = provider.wrap(Buffer.from('secret', 'utf8'));
    const forged = Buffer.from(wrapped);
    forged.writeUInt16BE(0x3002, 4);

    expect(() => provider.unwrap(forged)).toThrow(/does not implement/);
  });

  it('still reads format 1 values, and says they are legacy', () => {
    const plaintext = Buffer.from('operator decrypt key', 'utf8');
    const legacy = legacyWrap('master-key-1', plaintext);
    const provider = new EnvVarKekProvider('master-key-1');

    expect(provider.unwrap(legacy).equals(plaintext)).toBe(true);
    expect(provider.isLegacy(legacy)).toBe(true);
    expect(provider.isLegacy(provider.wrap(plaintext))).toBe(false);
  });

  it('a format 1 value whose IV begins with RWK2 is still read as format 1', () => {
    const masterKey = 'master-key-1';
    const key = createHash('sha256').update(masterKey, 'utf8').digest();
    const iv = Buffer.concat([Buffer.from('RWK2', 'ascii'), randomBytes(8)]);
    const cipher = createCipheriv('aes-256-gcm', key, iv);
    const plaintext = Buffer.from('unlucky iv', 'utf8');
    const legacy = Buffer.concat([iv, cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
    const provider = new EnvVarKekProvider(masterKey);

    expect(provider.unwrap(legacy).equals(plaintext)).toBe(true);
    expect(provider.isLegacy(legacy)).toBe(true);
  });

  it('derives its key with HKDF-SHA-384; the Java Kdf test pins the same inputs to the same output', () => {
    // wrap with a provider and open with an independent derivation of the documented inputs
    const key = Buffer.from(hkdfSync('sha384', Buffer.from('master-key-1'), Buffer.from(KEK_HKDF_SALT),
      Buffer.from(KEK_HKDF_INFO), 32));
    expect(key.toString('hex')).toBe('38de06a9448e013fee8320ccb9812c688d76f00f7e090295c4f44fdba7476708');
    const wrapped = new EnvVarKekProvider('master-key-1').wrap(Buffer.from('x', 'utf8'));
    const decipher = createDecipheriv('aes-256-gcm', key, wrapped.subarray(6, 18));
    decipher.setAAD(wrapped.subarray(0, 6));
    decipher.setAuthTag(wrapped.subarray(wrapped.length - 16));
    const opened = Buffer.concat([decipher.update(wrapped.subarray(18, wrapped.length - 16)), decipher.final()]);
    expect(opened.toString('utf8')).toBe('x');
  });
});
