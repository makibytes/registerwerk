// The RWS2 signature container and its evidence rules, in JavaScript, for checking exports outside Registerwerk.
//
// This mirrors backend crypto.api.CompositeSignature and crypto.internal.DefaultSignatureService. The container's
// bytes and the message every leg signs are pinned by golden vectors in both implementations
// (CompositeSignatureTest.java and verify-audit-export.test.mjs): change one side and the other test fails.
import { createPublicKey, verify } from 'node:crypto';

export const MAGIC = Buffer.from('RWS2', 'ascii');
const MESSAGE_PREFIX = Buffer.from('RWS2-signed-message', 'ascii');
export const MAX_LEGS = 8;

// code -> algorithm. `node` is how Node verifies it: the digest for ECDSA/RSA, null where the key type implies it.
// Falcon, secp256k1 and the STARK curve are listed so a container naming them decodes; Node cannot check them.
export const ALGORITHMS = new Map([
  [0x0001, { id: 'ed25519', keyType: 'ed25519', digest: null, quantumResistant: false }],
  [0x0002, { id: 'ecdsa-p256', keyType: 'ec', digest: 'sha256', quantumResistant: false }],
  [0x0003, { id: 'ecdsa-p384', keyType: 'ec', digest: 'sha384', quantumResistant: false }],
  [0x0004, { id: 'ecdsa-secp256k1', keyType: null, digest: null, quantumResistant: false }],
  [0x0005, { id: 'stark-ecdsa', keyType: null, digest: null, quantumResistant: false }],
  [0x0006, { id: 'rsa-pkcs1-sha256', keyType: 'rsa', digest: 'sha256', quantumResistant: false }],
  [0x0101, { id: 'ml-dsa-44', keyType: 'ml-dsa-44', digest: null, quantumResistant: true }],
  [0x0102, { id: 'ml-dsa-65', keyType: 'ml-dsa-65', digest: null, quantumResistant: true }],
  [0x0103, { id: 'ml-dsa-87', keyType: 'ml-dsa-87', digest: null, quantumResistant: true }],
  [0x0111, { id: 'falcon-512', keyType: null, digest: null, quantumResistant: true }],
  [0x0112, { id: 'falcon-1024', keyType: null, digest: null, quantumResistant: true }],
  [0x0201, { id: 'slh-dsa-sha2-128s', keyType: 'slh-dsa-sha2-128s', digest: null, quantumResistant: true }],
  [0x0202, { id: 'slh-dsa-sha2-192s', keyType: 'slh-dsa-sha2-192s', digest: null, quantumResistant: true }],
  [0x0203, { id: 'slh-dsa-sha2-256s', keyType: 'slh-dsa-sha2-256s', digest: null, quantumResistant: true }],
]);

export class MalformedSignatureError extends Error {}

/** Strict parse, like the Java side: unknown codes, a bad leg count, truncation and trailing bytes are errors. */
export function decodeRws2(bytes) {
  const buffer = Buffer.from(bytes);
  if (buffer.length < MAGIC.length || !buffer.subarray(0, MAGIC.length).equals(MAGIC)) {
    throw new MalformedSignatureError('not an RWS2 container');
  }
  let at = MAGIC.length;
  const need = (n) => {
    if (n > buffer.length - at) throw new MalformedSignatureError('truncated container');
  };
  const u8 = () => { need(1); return buffer[at++]; };
  const take = (n) => { need(n); const out = buffer.subarray(at, at + n); at += n; return out; };

  const purpose = take(u8()).toString('ascii');
  const count = u8();
  if (count < 1 || count > MAX_LEGS) throw new MalformedSignatureError(`leg count ${count} out of range`);
  const legs = [];
  for (let i = 0; i < count; i += 1) {
    need(2);
    const code = buffer.readUInt16BE(at);
    at += 2;
    const algorithm = ALGORITHMS.get(code);
    if (!algorithm) throw new MalformedSignatureError(`unknown algorithm code 0x${code.toString(16)}`);
    const kid = take(u8()).toString('utf8');
    need(4);
    const length = buffer.readUInt32BE(at);
    at += 4;
    if (length > buffer.length - at) throw new MalformedSignatureError(`signature length ${length} exceeds the data`);
    legs.push({ code, algorithm, kid, signature: Buffer.from(take(length)) });
  }
  if (at !== buffer.length) throw new MalformedSignatureError(`${buffer.length - at} trailing bytes`);
  if (new Set(legs.map((leg) => leg.code)).size !== legs.length) {
    throw new MalformedSignatureError('an algorithm appears twice');
  }
  return { purpose, legs };
}

/** What every leg signs: the purpose and the whole algorithm list in front of the data. */
export function signedMessage(purpose, codes, data) {
  const purposeBytes = Buffer.from(purpose, 'ascii');
  const list = Buffer.alloc(2 * codes.length);
  codes.forEach((code, i) => list.writeUInt16BE(code, 2 * i));
  return Buffer.concat([MESSAGE_PREFIX, Buffer.from([purposeBytes.length]), purposeBytes,
    Buffer.from([codes.length]), list, Buffer.from(data)]);
}

const canVerify = (state) => state !== 'PENDING';

function checkLeg(leg, message, purpose, keysByKid, broken) {
  const entry = keysByKid.get(leg.kid);
  if (!entry || entry.purpose !== purpose || !canVerify(entry.state)) return 'UNKNOWN_KEY';
  if (entry.algorithm !== leg.algorithm.id) return 'ALGORITHM_MISMATCH';
  if (!leg.algorithm.keyType) return 'UNSUPPORTED';
  let key;
  try {
    key = createPublicKey({ key: Buffer.from(entry.publicKey, 'base64'), format: 'der', type: 'spki' });
  } catch {
    return 'UNSUPPORTED'; // this Node does not know the key type (for example SLH-DSA on an older release)
  }
  if (key.asymmetricKeyType !== leg.algorithm.keyType) return 'ALGORITHM_MISMATCH';
  let ok = false;
  try {
    ok = verify(leg.algorithm.digest, message, key, leg.signature);
  } catch {
    ok = false;
  }
  if (!ok) return 'BAD_SIGNATURE';
  if (broken.has(leg.algorithm.id)) return 'VALID_BROKEN_ALGORITHM';
  return entry.state === 'COMPROMISED' ? 'VALID_COMPROMISED_KEY' : 'VALID';
}

/**
 * The same decision as the backend's SignatureService.verify.
 *
 * @param container the decoded RWS2 container
 * @param data      what was signed (for an export: the SHA-384 digest of the content before the trailer)
 * @param keys      the list from GET /api/v1/public/crypto/keys
 * @param options   purpose: the purpose the signature must have been made for; broken: algorithm ids the verifier
 *                  treats as broken, deprecated: ones it only tolerates; minPostQuantumLegs: how many counting quantum-resistant legs are required
 * @returns {{ outcome: 'EVIDENCE' | 'DEGRADED_EVIDENCE' | 'NOT_EVIDENCE' | 'INVALID', legs: object[], reason: string }}
 */
export function evaluate(container, data, keys, { purpose, broken = [], deprecated = [], minPostQuantumLegs = 1 }) {
  if (container.purpose !== purpose) {
    return { outcome: 'INVALID', legs: [], reason: `signed for ${container.purpose}, not ${purpose}` };
  }
  const keysByKid = new Map(keys.map((key) => [key.kid, key]));
  const brokenSet = new Set(broken);
  const message = signedMessage(container.purpose, container.legs.map((leg) => leg.code), data);
  const legs = container.legs.map((leg) => ({
    algorithm: leg.algorithm.id,
    kid: leg.kid,
    quantumResistant: leg.algorithm.quantumResistant,
    status: checkLeg(leg, message, purpose, keysByKid, brokenSet),
  }));
  const verifies = (leg) => leg.status === 'VALID' || leg.status === 'VALID_BROKEN_ALGORITHM'
    || leg.status === 'VALID_COMPROMISED_KEY';
  if (!legs.every(verifies)) return { outcome: 'INVALID', legs, reason: 'a leg does not verify' };

  const counting = legs.filter((leg) => leg.status === 'VALID');
  const countingPq = counting.filter((leg) => leg.quantumResistant).length;
  if (counting.length < 1 || countingPq < minPostQuantumLegs) {
    return {
      outcome: 'NOT_EVIDENCE',
      legs,
      reason: `only ${counting.length} leg(s) still count, of which ${countingPq} quantum-resistant; `
        + `${minPostQuantumLegs} needed`,
    };
  }
  const deprecatedSet = new Set(deprecated);
  const weakened = counting.length < legs.length || legs.some((leg) => deprecatedSet.has(leg.algorithm));
  return { outcome: weakened ? 'DEGRADED_EVIDENCE' : 'EVIDENCE', legs, reason: '' };
}
