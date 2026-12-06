import { createCipheriv, createDecipheriv, createHash, hkdfSync, randomBytes } from 'node:crypto';

/**
 * Port for Key-Encryption-Key (KEK) providers — mirrors the backend's own
 * `wallet.api.KekProvider` (Java) so the two envelope-encryption schemes stay conceptually
 * identical even though they're implemented in different languages for different secrets
 * (wallet private keys there, the operator-decrypt key here).
 */
export interface KekProvider {
  /** Human-readable name, useful in startup logs. */
  readonly name: string;

  /** Wraps (encrypts) plaintext. The returned buffer is opaque and only unwrappable by this provider. */
  wrap(plaintext: Buffer): Buffer;

  /** Unwraps (decrypts) a previously wrapped value. */
  unwrap(wrapped: Buffer): Buffer;

  /** True when `wrapped` is in an earlier format this provider still reads (optional; absent = never). */
  isLegacy?(wrapped: Buffer): boolean;
}

const GCM_IV_LEN = 12;
const GCM_TAG_LEN = 16;

/** Marks a wrapped value of format 2; a format 1 value is `iv || ciphertext || tag` and starts with a random IV. */
const MAGIC = Buffer.from('RWK2', 'ascii');
/** The registry code of AES-256-GCM (`AlgorithmId.AES_256_GCM` in the backend's crypto module). */
const AEAD_AES_256_GCM = 0x3001;
/** magic || u16 AEAD code: what a format 2 value says about itself, and what its tag authenticates. */
const HEADER = Buffer.concat([MAGIC, Buffer.from([AEAD_AES_256_GCM >> 8, AEAD_AES_256_GCM & 0xff])]);

/** HKDF-SHA-384 inputs of the key-encryption key; a vector in the tests pins them against the backend's `Kdf`. */
export const KEK_HKDF_SALT = 'registerwerk/relayer-kek';
export const KEK_HKDF_INFO = 'AES-256 key-encryption key v2';

/**
 * Dev/test-only KEK provider backed by an environment-variable master key. Follows the backend's
 * `wallet.internal.EnvVarKekProvider` and its crypto module: the AES-256 key is derived from the master key with
 * HKDF-SHA-384 (not a bare hash), and every wrapped value carries a header (`RWK2` and the AEAD's registry code)
 * that is also its AAD, so a wrapped value says how it was made and a changed header does not decrypt.
 *
 * Wire format 2: `"RWK2" || u16 aeadCode || iv(12) || ciphertext || tag(16)`.
 * Wire format 1 (read only): `iv(12) || ciphertext || tag(16)` under SHA-256(masterKey) with no AAD. It is still
 * accepted so an existing `OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` keeps working; {@link isLegacy} tells the caller
 * to wrap the key again with `npm run wrap-operator-key`.
 *
 * Not suitable for production: the master key sits in plaintext in the process environment,
 * exactly the property this provider exists to move the operator-decrypt key OUT of. Swap for a
 * real cloud-KMS-backed `KekProvider` (AWS KMS / Azure Key Vault / GCP KMS, matching the backend's
 * equivalents) before going live with real confidential-token viewer keys.
 */
export class EnvVarKekProvider implements KekProvider {
  readonly name = 'ENV_VAR_KEK';
  private readonly key: Buffer;
  private readonly legacyKey: Buffer;

  constructor(masterKey: string) {
    this.key = Buffer.from(
      hkdfSync('sha384', Buffer.from(masterKey, 'utf8'), Buffer.from(KEK_HKDF_SALT, 'utf8'),
        Buffer.from(KEK_HKDF_INFO, 'utf8'), 32)
    );
    this.legacyKey = createHash('sha256').update(masterKey, 'utf8').digest();
  }

  wrap(plaintext: Buffer): Buffer {
    const iv = randomBytes(GCM_IV_LEN);
    const cipher = createCipheriv('aes-256-gcm', this.key, iv);
    cipher.setAAD(HEADER);
    const ciphertext = Buffer.concat([cipher.update(plaintext), cipher.final()]);
    return Buffer.concat([HEADER, iv, ciphertext, cipher.getAuthTag()]);
  }

  unwrap(wrapped: Buffer): Buffer {
    if (wrapped.length >= HEADER.length + GCM_IV_LEN + GCM_TAG_LEN && wrapped.subarray(0, MAGIC.length).equals(MAGIC)) {
      const code = wrapped.readUInt16BE(MAGIC.length);
      if (code === AEAD_AES_256_GCM) {
        try {
          return open(this.key, wrapped.subarray(HEADER.length), HEADER);
        } catch (e) {
          // A format 1 value whose random IV happens to begin with the magic (2^-32): fall through to format 1.
          if (!this.opensAsLegacy(wrapped)) {
            throw e;
          }
        }
      } else if (!this.opensAsLegacy(wrapped)) {
        throw new Error(`Wrapped value names AEAD 0x${code.toString(16)}, which this build does not implement`);
      }
    }
    return open(this.legacyKey, wrapped, undefined);
  }

  /** True for a value in the earlier format 1 (no header, SHA-256 key, no AAD); wrap it again to move it on. */
  isLegacy(wrapped: Buffer): boolean {
    const hasHeader = wrapped.length >= HEADER.length + GCM_IV_LEN + GCM_TAG_LEN
      && wrapped.subarray(0, MAGIC.length).equals(MAGIC);
    if (hasHeader) {
      try {
        open(this.key, wrapped.subarray(HEADER.length), HEADER);
        return false;
      } catch {
        // fall through
      }
    }
    return this.opensAsLegacy(wrapped);
  }

  private opensAsLegacy(wrapped: Buffer): boolean {
    try {
      open(this.legacyKey, wrapped, undefined);
      return true;
    } catch {
      return false;
    }
  }
}

/** AES-256-GCM open of `iv || ciphertext || tag` (Node returns the tag separately, so it is split off here). */
function open(key: Buffer, body: Buffer, aad: Buffer | undefined): Buffer {
  if (body.length < GCM_IV_LEN + GCM_TAG_LEN) {
    throw new Error('Wrapped value is too short to contain an IV and a GCM tag');
  }
  const iv = body.subarray(0, GCM_IV_LEN);
  const tag = body.subarray(body.length - GCM_TAG_LEN);
  const ciphertext = body.subarray(GCM_IV_LEN, body.length - GCM_TAG_LEN);
  const decipher = createDecipheriv('aes-256-gcm', key, iv);
  if (aad) {
    decipher.setAAD(aad);
  }
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(ciphertext), decipher.final()]);
}

/**
 * Placeholder for a cloud-KMS-backed provider. Mirrors the backend's AWS_KMS / GCP_KMS /
 * AZURE_KEY_VAULT provider names so the selection mechanism ({@link createKekProvider}) is in place,
 * but no vendor client is bundled: every method throws until a real implementation is wired for a
 * chosen target (parked decision T7-05). Failing loudly beats silently falling back to the
 * environment-variable provider.
 */
class UnconfiguredKekProvider implements KekProvider {
  constructor(readonly name: string) {}

  wrap(): Buffer {
    throw new Error(`KEK provider ${this.name} is not configured in this build`);
  }

  unwrap(): Buffer {
    throw new Error(`KEK provider ${this.name} is not configured in this build`);
  }
}

export const KEK_PROVIDER_NAMES = ['ENV_VAR', 'AWS_KMS', 'GCP_KMS', 'AZURE_KEY_VAULT'] as const;
export type KekProviderName = (typeof KEK_PROVIDER_NAMES)[number];

/**
 * Registry of KEK providers keyed by `RELAYER_KEK_PROVIDER`. Only `ENV_VAR` is functional; the KMS
 * entries are stubs that throw "not configured" when used.
 */
export function createKekProvider(name: string, env: NodeJS.ProcessEnv = process.env): KekProvider {
  switch (name) {
    case 'ENV_VAR': {
      const masterKey = env.RELAYER_KEK_MASTER_KEY;
      if (!masterKey || masterKey.trim() === '') {
        throw new Error('Missing required environment variable: RELAYER_KEK_MASTER_KEY');
      }
      return new EnvVarKekProvider(masterKey);
    }
    case 'AWS_KMS':
    case 'GCP_KMS':
    case 'AZURE_KEY_VAULT':
      return new UnconfiguredKekProvider(name);
    default:
      throw new Error(`RELAYER_KEK_PROVIDER must be one of ${KEK_PROVIDER_NAMES.join(', ')}, got: ${name}`);
  }
}
