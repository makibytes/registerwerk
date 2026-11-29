import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { prepareTrex, RELAXED_PRAGMA, SECURITY_PATCHES, UPSTREAM_PRAGMA } from './prepare-trex.mjs';

function fixture(files) {
  const root = mkdtempSync(join(tmpdir(), 'trex-'));
  const source = join(root, 'src');
  for (const [name, content] of Object.entries(files)) {
    mkdirSync(join(source, name, '..'), { recursive: true });
    writeFileSync(join(source, name), content);
  }
  return { source, target: join(root, 'out') };
}

test('relaxes only the pragma and leaves the upstream sources untouched', () => {
  const body = `// header\n${UPSTREAM_PRAGMA}\ncontract A { uint256 x = 0.8.30; }\n`;
  const { source, target } = fixture({ 'token/A.sol': body });
  assert.equal(prepareTrex(source, target, []), 1);
  assert.equal(readFileSync(join(target, 'token/A.sol'), 'utf8'), body.replace(UPSTREAM_PRAGMA, RELAXED_PRAGMA));
  assert.equal(readFileSync(join(source, 'token/A.sol'), 'utf8'), body);
});

test('fails and writes nothing when upstream changes a pragma', () => {
  const { source, target } = fixture({
    'A.sol': `${UPSTREAM_PRAGMA}\n`,
    'B.sol': 'pragma solidity 0.8.31;\n',
  });
  assert.throws(() => prepareTrex(source, target, []), /review these upstream changes/);
  assert.equal(existsSync(target), false);
});

test('fails on an uninitialised submodule', () => {
  const { source, target } = fixture({ 'README.md': 'empty' });
  assert.throws(() => prepareTrex(source, target, []), /git submodule update/);
});

test('removes files that upstream deleted', () => {
  const { source, target } = fixture({ 'A.sol': `${UPSTREAM_PRAGMA}\n` });
  mkdirSync(target, { recursive: true });
  writeFileSync(join(target, 'Stale.sol'), 'stale');
  prepareTrex(source, target, []);
  assert.equal(existsSync(join(target, 'Stale.sol')), false);
});

test('leaves out the upstream test fixtures', () => {
  const { source, target } = fixture({ 'A.sol': `${UPSTREAM_PRAGMA}\n`, '_testContracts/NoPragma.sol': 'contract T {}' });
  assert.equal(prepareTrex(source, target, []), 1);
  assert.equal(existsSync(join(target, '_testContracts')), false);
});

test('refuses an upstream revision with the rejected ownership entry point', () => {
  const { source, target } = fixture({
    'roles/Ownable.sol': `${UPSTREAM_PRAGMA}\ncontract O { function postInit(address o) external {} }\n`,
  });
  assert.throws(() => prepareTrex(source, target, []), /failed security review/);
  assert.equal(existsSync(target), false);
});

const patch = { id: 'X#1', file: 'A.sol', find: 'ask(untrusted)', replace: 'ask(trusted$&)' };

test('applies a security patch literally to the copy only', () => {
  const body = `${UPSTREAM_PRAGMA}\ncontract A { function f() { ask(untrusted); } }\n`;
  const { source, target } = fixture({ 'A.sol': body });
  prepareTrex(source, target, [patch]);
  assert.ok(readFileSync(join(target, 'A.sol'), 'utf8').includes('ask(trusted$&);'));
  assert.equal(readFileSync(join(source, 'A.sol'), 'utf8'), body);
});

for (const [name, files] of [
  ['the patched text is gone', { 'A.sol': `${UPSTREAM_PRAGMA}\n` }],
  ['the patched text occurs twice', { 'A.sol': `${UPSTREAM_PRAGMA}\n// ask(untrusted) ask(untrusted)\n` }],
  ['the patched file is gone', { 'B.sol': `${UPSTREAM_PRAGMA}\n` }],
]) {
  test(`fails and writes nothing when ${name}`, () => {
    const { source, target } = fixture(files);
    assert.throws(() => prepareTrex(source, target, [patch]), /X#1 \(A\.sol\)/);
    assert.equal(existsSync(target), false);
  });
}

test('the shipped patches target the identity registry', () => {
  assert.deepEqual(SECURITY_PATCHES.map(({ id, file }) => [id, file]), [
    ['ERC-3643#101', 'registry/implementation/IdentityRegistry.sol'],
  ]);
});
