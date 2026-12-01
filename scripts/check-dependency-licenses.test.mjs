import { test } from 'node:test';
import assert from 'node:assert/strict';
import { inspect, isAllowed } from './check-dependency-licenses.mjs';

test('accepts a permissive alternative and rejects copyleft-only licences', () => {
  assert.ok(isAllowed('MIT'));
  assert.ok(isAllowed('(MIT OR GPL-3.0-only)'));
  assert.ok(!isAllowed('GPL-3.0-only'));
  assert.ok(!isAllowed('LGPL-3.0'));
  assert.ok(!isAllowed('MIT AND GPL-2.0-only'));
  assert.ok(!isAllowed('UNKNOWN'));
});

test('reports runtime and development packages separately', () => {
  const result = inspect({
    packages: {
      '': { license: 'MIT' },
      'node_modules/a': { version: '1.0.0', license: 'AGPL-3.0' },
      'node_modules/b': { version: '2.0.0', license: 'LGPL-3.0', dev: true },
      'node_modules/c/node_modules/khroma': { version: '2.1.0' },
      'node_modules/d': { version: '3.0.0' },
    },
  });
  assert.deepEqual(result.runtime, ['a@1.0.0: AGPL-3.0', 'd@3.0.0: UNKNOWN']);
  assert.deepEqual(result.development, ['b@2.0.0: LGPL-3.0']);
});
