#!/usr/bin/env node
// Tests of the offline audit-export verifier with real Ed25519 and ML-DSA-65 keys (Node 24 or newer).
// Run: node scripts/verify-audit-export.test.mjs

import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash, generateKeyPairSync, sign } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { decodeRws2, evaluate, MalformedSignatureError, signedMessage } from './audit-export-lib.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const script = path.join(here, 'verify-audit-export.mjs');

// Pinned in backend CompositeSignatureTest.java too: the two implementations must agree byte for byte.
const GOLDEN_CONTAINER = '52575332' + '09' + '61756469742d726f77' + '02'
  + '0001' + '02' + '6b31' + '00000003' + 'aabbcc'
  + '0102' + '02' + '6b32' + '00000002' + 'ddee';
const GOLDEN_MESSAGE = '525753322d7369676e65642d6d6573736167650c61756469742d6578706f7274020001010278';

test('the container the Java side pins decodes to the same legs', () => {
  const container = decodeRws2(Buffer.from(GOLDEN_CONTAINER, 'hex'));
  assert.equal(container.purpose, 'audit-row');
  assert.deepEqual(container.legs.map((l) => [l.algorithm.id, l.kid, l.signature.toString('hex')]),
    [['ed25519', 'k1', 'aabbcc'], ['ml-dsa-65', 'k2', 'ddee']]);
});

test('every leg signs the same message the Java side pins: purpose and algorithm list before the data', () => {
  assert.equal(signedMessage('audit-export', [0x0001, 0x0102], Buffer.from('x')).toString('hex'), GOLDEN_MESSAGE);
});

test('malformed containers are refused with a reason, never half-read', () => {
  const good = Buffer.from(GOLDEN_CONTAINER, 'hex');
  assert.throws(() => decodeRws2(Buffer.from('RWH1....')), /not an RWS2/);
  assert.throws(() => decodeRws2(good.subarray(0, good.length - 1)), /exceeds the data/);
  assert.throws(() => decodeRws2(good.subarray(0, 8)), MalformedSignatureError);
  assert.throws(() => decodeRws2(Buffer.concat([good, Buffer.from([0])])), /trailing/);
  const unknown = Buffer.from(good);
  unknown[4 + 1 + 9 + 1] = 0x7f;
  assert.throws(() => decodeRws2(unknown), /algorithm code/);
  assert.throws(() => decodeRws2(Buffer.from('52575332' + '09' + '61756469742d726f77' + '00', 'hex')), /leg count/);
});

// ── an export signed with real keys ──────────────────────────────────────────────────────────────────────────

const edPair = generateKeyPairSync('ed25519');
const mlPair = generateKeyPairSync('ml-dsa-65');
const spki = (pair) => pair.publicKey.export({ type: 'spki', format: 'der' }).toString('base64');

function key(kid, algorithm, pair, state = 'ACTIVE', purpose = 'audit-export') {
  return { kid, purpose, algorithm, publicKey: spki(pair), fingerprint: 'x', state };
}
const KEYS = [key('exp-ed-1', 'ed25519', edPair), key('exp-ml-1', 'ml-dsa-65', mlPair)];

function container(legs, purpose = 'audit-export', data) {
  const message = signedMessage(purpose, legs.map((l) => l.code), data);
  const parts = [Buffer.from('RWS2'), Buffer.from([purpose.length]), Buffer.from(purpose), Buffer.from([legs.length])];
  for (const leg of legs) {
    const signature = sign(null, message, leg.pair.privateKey);
    const head = Buffer.alloc(2);
    head.writeUInt16BE(leg.code);
    const length = Buffer.alloc(4);
    length.writeUInt32BE(signature.length);
    parts.push(head, Buffer.from([leg.kid.length]), Buffer.from(leg.kid), length, signature);
  }
  return Buffer.concat(parts);
}

const ED = { code: 0x0001, kid: 'exp-ed-1', pair: edPair };
const ML = { code: 0x0102, kid: 'exp-ml-1', pair: mlPair };

function exportFile(legs = [ED, ML], { format = 4, purpose = 'audit-export', body = 'id,eventType\r\n1,ASSET_APPROVED\r\n' } = {}) {
  const content = `# exportFormat=registerwerk-audit-export/${format}\r\n${body}`;
  const digest = createHash('sha384').update(content).digest();
  const trailer = `# digest-sha384=${digest.toString('hex')}\r\n# signature-rws2=${container(legs, purpose, digest).toString('base64')}\r\n`;
  return content + trailer;
}

function run(contents, keys, ...extra) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'registerwerk-export-'));
  fs.writeFileSync(path.join(dir, 'export.csv'), contents);
  fs.writeFileSync(path.join(dir, 'keys.json'), JSON.stringify(keys));
  const result = spawnSync(process.execPath, [script, path.join(dir, 'export.csv'), path.join(dir, 'keys.json'), ...extra],
    { encoding: 'utf8' });
  fs.rmSync(dir, { recursive: true, force: true });
  return { status: result.status, out: result.stdout, err: result.stderr };
}

test('a format 4 export with both legs verifies', () => {
  const result = run(exportFile(), KEYS);
  assert.equal(result.status, 0, result.err);
  assert.match(result.out, /VERIFIED/);
  assert.doesNotMatch(result.out, /degraded/);
});

test('a changed byte in the content fails on the digest', () => {
  const result = run(exportFile().replace('ASSET_APPROVED', 'ASSET_REJECTED'), KEYS);
  assert.equal(result.status, 1);
  assert.match(result.err, /does not match its digest/);
});

test('a stripped leg does not pass as a one-leg signature: the leg list is part of what each leg signed', () => {
  const content = '# exportFormat=registerwerk-audit-export/4\r\nid\r\n';
  const digest = createHash('sha384').update(content).digest();
  const full = decodeRws2(container([ED, ML], 'audit-export', digest));
  // Keep the Ed25519 leg's bytes, but present it as a signature that names only Ed25519.
  const edOnly = Buffer.concat([Buffer.from('RWS2'), Buffer.from([12]), Buffer.from('audit-export'), Buffer.from([1]),
    Buffer.from([0x00, 0x01]), Buffer.from([full.legs[0].kid.length]), Buffer.from(full.legs[0].kid),
    Buffer.from([0, 0, 0, full.legs[0].signature.length]), full.legs[0].signature]);
  const file = content + `# digest-sha384=${digest.toString('hex')}\r\n# signature-rws2=${edOnly.toString('base64')}\r\n`;
  const result = run(file, KEYS);
  assert.equal(result.status, 1);
  assert.match(result.err, /INVALID/);
});

test('a signature made for another purpose is refused', () => {
  const result = run(exportFile([ED, ML], { purpose: 'audit-row' }), KEYS.map((k) => ({ ...k, purpose: 'audit-row' })));
  assert.equal(result.status, 1);
  assert.match(result.err, /signed for audit-row, not audit-export/);
});

test('a leg whose key is unknown is invalid', () => {
  const result = run(exportFile(), [KEYS[0]]);
  assert.equal(result.status, 1);
  assert.match(result.err, /INVALID/);
  assert.match(result.out, /UNKNOWN_KEY/);
});

test('a compromised classical key degrades the export: the post-quantum leg carries the trust', () => {
  const result = run(exportFile(), [key('exp-ed-1', 'ed25519', edPair, 'COMPROMISED'), KEYS[1]]);
  assert.equal(result.status, 0, result.err);
  assert.match(result.out, /VERIFIED \(degraded/);
  assert.match(result.out, /VALID_COMPROMISED_KEY/);
});

test('with the post-quantum key compromised too, the export is no longer evidence', () => {
  const result = run(exportFile(), [key('exp-ed-1', 'ed25519', edPair, 'COMPROMISED'), key('exp-ml-1', 'ml-dsa-65', mlPair, 'COMPROMISED')]);
  assert.equal(result.status, 1);
  assert.match(result.err, /NOT_EVIDENCE/);
});

test('--broken makes the verifier treat an algorithm as broken without any key being marked', () => {
  assert.match(run(exportFile(), KEYS, '--broken', 'ed25519').out, /VERIFIED \(degraded/);
  const both = run(exportFile(), KEYS, '--broken', 'ed25519,ml-dsa-65');
  assert.equal(both.status, 1);
  assert.match(both.err, /NOT_EVIDENCE/);
});

test('a verify-only key still counts, which is what rotating the keys relies on', () => {
  const result = run(exportFile(), [key('exp-ed-1', 'ed25519', edPair, 'VERIFY_ONLY'), key('exp-ml-1', 'ml-dsa-65', mlPair, 'VERIFY_ONLY')]);
  assert.equal(result.status, 0, result.err);
  assert.doesNotMatch(result.out, /degraded/);
});

test('the export format is signed content: an RWS2 trailer under an older format line is refused', () => {
  const result = run(exportFile([ED, ML], { format: 3 }), KEYS);
  assert.equal(result.status, 1);
  assert.match(result.err, /RWS2 trailer on an export that says/);
});

test('a legacy trailer on a format 4 export is refused: the trailer cannot be swapped for the older one', () => {
  const content = '# exportFormat=registerwerk-audit-export/4\r\nid\r\n';
  const digest = createHash('sha384').update(content).digest();
  const file = content + `# digest-sha384=${digest.toString('hex')}\r\n`
    + `# signature-ed25519=${sign(null, digest, edPair.privateKey).toString('base64')}\r\n`
    + `# signature-ml-dsa-65=${sign(null, digest, mlPair.privateKey).toString('base64')}\r\n`;
  const result = run(file, { ed25519PublicKeyBase64: spki(edPair), mlDsa65PublicKeyBase64: spki(mlPair) });
  assert.equal(result.status, 1);
  assert.match(result.err, /unexpected trailer fields for format 4/);
});

test('a format 3 export still verifies against the signing-key file', () => {
  const content = '# exportFormat=registerwerk-audit-export/3\r\nid\r\n';
  const digest = createHash('sha384').update(content).digest();
  const file = content + `# digest-sha384=${digest.toString('hex')}\r\n`
    + `# signature-ed25519=${sign(null, digest, edPair.privateKey).toString('base64')}\r\n`
    + `# signature-ml-dsa-65=${sign(null, digest, mlPair.privateKey).toString('base64')}\r\n`;
  const result = run(file, { ed25519PublicKeyBase64: spki(edPair), mlDsa65PublicKeyBase64: spki(mlPair) });
  assert.equal(result.status, 0, result.err);
  assert.match(result.out, /VERIFIED/);
});

test('evaluate reports the same outcomes as the backend for a leg the Node release cannot check', () => {
  const digest = createHash('sha384').update('x').digest();
  const falconKey = { kid: 'f1', purpose: 'audit-export', algorithm: 'falcon-512', publicKey: 'AA==', state: 'ACTIVE' };
  const falcon = decodeRws2(Buffer.concat([Buffer.from('RWS2'), Buffer.from([12]), Buffer.from('audit-export'), Buffer.from([1]),
    Buffer.from([0x01, 0x11]), Buffer.from([2]), Buffer.from('f1'), Buffer.from([0, 0, 0, 1]), Buffer.from([7])]));
  assert.equal(evaluate(falcon, digest, [falconKey], { purpose: 'audit-export' }).outcome, 'INVALID');
});
