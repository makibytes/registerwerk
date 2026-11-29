#!/usr/bin/env node
// Verifies a signed audit export outside Registerwerk (Node 24 or newer, which has ML-DSA).
//
//   node scripts/verify-audit-export.mjs <export.csv> <signing-key.json>
//   node scripts/verify-audit-export.mjs <export.csv> <signing-key.json> --ed25519-signature <hex>
//
// <signing-key.json> is the response of GET /api/v1/audit/signing-key, obtained independently of the export.
// Current exports (exportFormat=registerwerk-audit-export/3) carry their digest and hybrid signature in the
// trailer; both the Ed25519 and the ML-DSA-65 signature must verify. Exports made before hybrid signing
// (format 2) are signed with Ed25519 over their SHA-256 digest: pass the X-Export-Signature-Ed25519 header
// value that came with the download.
import { createHash, createPublicKey, verify } from 'node:crypto';
import { readFileSync } from 'node:fs';

function fail(message) {
  console.error(`FAILED: ${message}`);
  process.exit(1);
}

const [file, keyFile, flag, legacySignature] = process.argv.slice(2);
if (!file || !keyFile || (flag && (flag !== '--ed25519-signature' || !legacySignature))) {
  fail('usage: verify-audit-export.mjs <export.csv> <signing-key.json> [--ed25519-signature <hex>]');
}

const keys = JSON.parse(readFileSync(keyFile, 'utf8'));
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

const bytes = readFileSync(file);
const marker = Buffer.from('# digest-sha384=');
const at = bytes.lastIndexOf(marker);

if (flag) {
  // Format 2: the whole file is signed, via its SHA-256 digest, with Ed25519 only.
  const digest = createHash('sha256').update(bytes).digest();
  check(digest, publicKey(keys.ed25519PublicKeyBase64 ?? keys.publicKeyBase64, 'ed25519'),
    Buffer.from(legacySignature, 'hex'), 'Ed25519');
  console.log('VERIFIED (export made before hybrid signing: Ed25519 only)');
} else {
  if (at < 0) fail('no signature trailer: the export is unsigned or truncated (format 2 needs --ed25519-signature)');
  const content = bytes.subarray(0, at);
  const trailer = Object.fromEntries(bytes.subarray(at).toString('utf8').split('\r\n').filter(Boolean)
    .map((line) => /^# ([a-z0-9-]+)=(.*)$/.exec(line) ?? fail(`unexpected line after the signed content: ${line.slice(0, 40)}`))
    .map(([, name, value]) => [name, value]));
  const names = Object.keys(trailer).sort().join(',');
  if (names !== 'digest-sha384,signature-ed25519,signature-ml-dsa-65') fail(`unexpected trailer fields: ${names}`);
  const digest = createHash('sha384').update(content).digest();
  if (digest.toString('hex') !== trailer['digest-sha384']) fail('the content does not match its digest (file changed)');
  console.log(`ok   SHA-384 digest of ${content.length} bytes`);
  check(digest, publicKey(keys.ed25519PublicKeyBase64, 'ed25519'),
    Buffer.from(trailer['signature-ed25519'], 'base64'), 'Ed25519');
  check(digest, publicKey(keys.mlDsa65PublicKeyBase64, 'ml-dsa-65'),
    Buffer.from(trailer['signature-ml-dsa-65'], 'base64'), 'ML-DSA-65');
  console.log('VERIFIED');
}
