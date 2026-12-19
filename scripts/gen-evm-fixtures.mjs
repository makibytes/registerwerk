#!/usr/bin/env node
// Writes the creation bytecode that backend integration tests deploy on a local chain, from Foundry's build output.
//
//   (cd contracts && forge build) && node scripts/gen-evm-fixtures.mjs          write the fixtures
//   (cd contracts && forge build) && node scripts/gen-evm-fixtures.mjs --check  fail when one is stale
//
// The check ignores solc's trailing metadata hash, so editing a comment does not stale a fixture.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const target = join(root, 'backend/src/test/resources/evm-fixtures');
const contracts = ['SlhDsaSha2128sVerifier', 'RegistryAccount', 'RegistryClaimIssuer', 'MockClaimSubject'];
const check = process.argv.includes('--check');

/** The bytecode without the CBOR metadata whose length its last two bytes state. */
const code = (hex) => hex.slice(0, hex.length - 2 * (parseInt(hex.slice(-4), 16) + 2));

const stale = [];
mkdirSync(target, { recursive: true });
for (const name of contracts) {
  const artifact = JSON.parse(readFileSync(join(root, `contracts/out/${name}.sol/${name}.json`), 'utf8'));
  const bytecode = artifact.bytecode.object;
  const file = join(target, `${name}.bin`);
  if (!check) {
    writeFileSync(file, `${bytecode}\n`);
    continue;
  }
  let committed = '';
  try {
    committed = readFileSync(file, 'utf8').trim();
  } catch {
    // reported as stale below
  }
  if (code(committed) !== code(bytecode)) stale.push(name);
}

if (stale.length) {
  console.error(`Stale backend test bytecode: ${stale.join(', ')}. Run node scripts/gen-evm-fixtures.mjs.`);
  process.exit(1);
}
console.log(check ? 'Backend test bytecode matches the contracts.' : `Wrote ${contracts.length} fixtures.`);
