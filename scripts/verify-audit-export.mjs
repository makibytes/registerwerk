#!/usr/bin/env node
// Verifies a signed audit export outside Registerwerk (Node 24 or newer, which has ML-DSA).
//
//   node scripts/verify-audit-export.mjs <export.csv> <keys.json> [--broken <ids>] [--deprecated <ids>] [--min-pq <n>]
//   node scripts/verify-audit-export.mjs <export.csv> <signing-key.json>                    (format 3)
//   node scripts/verify-audit-export.mjs <export.csv> <signing-key.json> --ed25519-signature <hex>   (format 2)
//
// Current exports (exportFormat=registerwerk-audit-export/4) end with an RWS2 signature: one leg per algorithm,
// each naming the key that made it. <keys.json> is the response of GET /api/v1/public/crypto/keys, obtained
// independently of the export. The result follows the evidence rules the backend uses:
//   EVIDENCE           every leg verifies and counts
//   DEGRADED_EVIDENCE  evidence, but a leg is compromised, broken or deprecated and the others carry it
//   NOT_EVIDENCE       every leg verifies, but too few counting legs remain (exit 1)
//   INVALID            a leg does not verify, the content changed, or the container is malformed (exit 1)
// --broken / --deprecated name algorithm ids you consider broken or merely tolerated (for example
// --broken ed25519 after a break is announced); --min-pq is how many counting quantum-resistant legs you require
// (default 1).
//
// Format 3 (digest-sha384 plus signature-ed25519 and signature-ml-dsa-65 in the trailer, keys from
// GET /api/v1/audit/signing-key) and format 2 (Ed25519 over the SHA-256 digest, the X-Export-Signature-Ed25519
// header passed with --ed25519-signature) are still verified, with their own key file.
import { createHash, createPublicKey, verify } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { decodeRws2, evaluate, MalformedSignatureError } from './audit-export-lib.mjs';

function fail(message) {
  console.error(`FAILED: ${message}`);
  process.exit(1);
}

const USAGE = 'usage: verify-audit-export.mjs <export.csv> <keys.json> [--broken <ids>] [--deprecated <ids>] '
  + '[--min-pq <n>] | [--ed25519-signature <hex>]';

const positional = [];
const options = {};
const args = process.argv.slice(2);
for (let i = 0; i < args.length; i += 1) {
  if (args[i].startsWith('--')) {
    if (i + 1 >= args.length) fail(USAGE);
    options[args[i]] = args[i + 1];
    i += 1;
  } else {
    positional.push(args[i]);
  }
}
const [file, keyFile] = positional;
const known = new Set(['--broken', '--deprecated', '--min-pq', '--ed25519-signature']);
if (!file || !keyFile || positional.length !== 2 || Object.keys(options).some((o) => !known.has(o))) fail(USAGE);
const list = (name) => (options[name] ? options[name].split(',').map((s) => s.trim()).filter(Boolean) : []);
const minPq = options['--min-pq'] === undefined ? 1 : Number(options['--min-pq']);
if (!Number.isInteger(minPq) || minPq < 0) fail('--min-pq must be a whole number');

const keyDocument = JSON.parse(readFileSync(keyFile, 'utf8'));
const bytes = readFileSync(file);

const publicKey = (base64, algorithm) => {
  if (!base64) fail(`the signing key file has no ${algorithm} public key`);
  const key = createPublicKey({ key: Buffer.from(base64, 'base64'), format: 'der', type: 'spki' });
  if (key.asymmetricKeyType !== algorithm) fail(`expected an ${algorithm} key, got ${key.asymmetricKeyType}`);
  return key;
};
const check = (digest, key, signature, name) => {
  if (!verify(null, digest, key, signature)) fail(`the ${name} signature does not match`);
  console.log(`ok   ${name} signature`);
};

const marker = Buffer.from('# digest-sha384=');
const at = bytes.lastIndexOf(marker);

function splitTrailer() {
  if (at < 0) fail('no signature trailer: the export is unsigned or truncated (format 2 needs --ed25519-signature)');
  const content = bytes.subarray(0, at);
  const trailer = Object.fromEntries(bytes.subarray(at).toString('utf8').split('\r\n').filter(Boolean)
    .map((line) => /^# ([a-z0-9-]+)=(.*)$/.exec(line) ?? fail(`unexpected line after the signed content: ${line.slice(0, 40)}`))
    .map(([, name, value]) => [name, value]));
  const digest = createHash('sha384').update(content).digest();
  if (digest.toString('hex') !== trailer['digest-sha384']) fail('the content does not match its digest (file changed)');
  console.log(`ok   SHA-384 digest of ${content.length} bytes`);
  const format = /^# exportFormat=(.*)$/m.exec(content.subarray(0, 512).toString('utf8'))?.[1]?.trim();
  return { trailer, digest, format };
}

if (options['--ed25519-signature']) {
  // Format 2: the whole file is signed, via its SHA-256 digest, with Ed25519 only.
  const digest = createHash('sha256').update(bytes).digest();
  check(digest, publicKey(keyDocument.ed25519PublicKeyBase64 ?? keyDocument.publicKeyBase64, 'ed25519'),
    Buffer.from(options['--ed25519-signature'], 'hex'), 'Ed25519');
  console.log('VERIFIED (export made before hybrid signing: Ed25519 only)');
} else {
  const { trailer, digest, format } = splitTrailer();
  const names = Object.keys(trailer).sort().join(',');
  // The format line is inside the signed content, so it cannot be changed without breaking the digest: a v4 export
  // must end with an RWS2 signature, never with the older trailer.
  if (format === 'registerwerk-audit-export/4' || names === 'digest-sha384,signature-rws2') {
    if (names !== 'digest-sha384,signature-rws2') fail(`unexpected trailer fields for format 4: ${names}`);
    if (format !== 'registerwerk-audit-export/4') fail(`an RWS2 trailer on an export that says ${format}`);
    const keys = Array.isArray(keyDocument) ? keyDocument : keyDocument.keys;
    if (!Array.isArray(keys)) fail('expected the key list from GET /api/v1/public/crypto/keys');
    let container;
    try {
      container = decodeRws2(Buffer.from(trailer['signature-rws2'], 'base64'));
    } catch (e) {
      if (e instanceof MalformedSignatureError) fail(`malformed RWS2 signature: ${e.message}`);
      throw e;
    }
    const result = evaluate(container, digest, keys, {
      purpose: 'audit-export', broken: list('--broken'), deprecated: list('--deprecated'), minPostQuantumLegs: minPq,
    });
    for (const leg of result.legs) {
      console.log(`${leg.status === 'VALID' ? 'ok  ' : 'note'} ${leg.algorithm} leg, key ${leg.kid}: ${leg.status}`);
    }
    if (result.outcome === 'EVIDENCE') console.log('VERIFIED');
    else if (result.outcome === 'DEGRADED_EVIDENCE') console.log('VERIFIED (degraded: a leg no longer counts, the others carry the trust)');
    else fail(`${result.outcome}${result.reason ? `: ${result.reason}` : ''}`);
  } else {
    // Format 3: hybrid Ed25519 + ML-DSA-65 over the digest, keys from /api/v1/audit/signing-key.
    if (names !== 'digest-sha384,signature-ed25519,signature-ml-dsa-65') fail(`unexpected trailer fields: ${names}`);
    check(digest, publicKey(keyDocument.ed25519PublicKeyBase64, 'ed25519'),
      Buffer.from(trailer['signature-ed25519'], 'base64'), 'Ed25519');
    check(digest, publicKey(keyDocument.mlDsa65PublicKeyBase64, 'ml-dsa-65'),
      Buffer.from(trailer['signature-ml-dsa-65'], 'base64'), 'ML-DSA-65');
    console.log('VERIFIED');
  }
}
