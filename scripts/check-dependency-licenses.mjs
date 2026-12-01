#!/usr/bin/env node
// Fails when a runtime npm dependency in any committed package-lock.json has a licence outside the allow
// list (GPL, LGPL, AGPL or unknown among them). Reads the lockfiles only: nothing is installed or fetched.
// Development-only packages are listed but do not fail the check. See THIRD-PARTY-NOTICES.md.
//
// Usage: node scripts/check-dependency-licenses.mjs
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ALLOWED = new Set([
  'MIT', 'MIT-0', 'ISC', '0BSD', 'BSD-2-Clause', 'BSD-3-Clause', 'BSD-3-Clause-Clear', 'Apache-2.0',
  'BlueOak-1.0.0', 'CC0-1.0', 'CC-BY-3.0', 'CC-BY-4.0', 'Unlicense', 'Zlib', 'OFL-1.1', 'Python-2.0',
  'MPL-2.0', 'EPL-2.0',
]);

// Runtime packages whose lockfile entry carries no licence; the licence was checked at the source.
const VERIFIED = new Map([
  ['khroma', 'MIT (license file in the package)'],
  ['@graphprotocol/graph-ts', 'MIT OR Apache-2.0 (graphprotocol/graph-tooling)'],
]);

// SPDX expressions in lockfiles are flat: alternatives joined by OR, each possibly joined by AND.
export function isAllowed(expression) {
  return String(expression)
    .replace(/[()]/g, '')
    .split(/\s+OR\s+/)
    .some((choice) => choice.split(/\s+AND\s+/).every((id) => ALLOWED.has(id.trim())));
}

export function inspect(lock) {
  const runtime = [];
  const development = [];
  for (const [path, entry] of Object.entries(lock.packages ?? {})) {
    if (!path.includes('node_modules/') || entry.link) continue;
    const name = path.split('node_modules/').pop();
    const licence = entry.license?.type ?? entry.license ?? 'UNKNOWN';
    if (isAllowed(licence) || (licence === 'UNKNOWN' && VERIFIED.has(name))) continue;
    (entry.dev ? development : runtime).push(`${name}@${entry.version}: ${licence}`);
  }
  return { runtime: [...new Set(runtime)].sort(), development: [...new Set(development)].sort() };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const lockfiles = execFileSync('git', ['ls-files', '*package-lock.json'], { cwd: root, encoding: 'utf8' })
    .split('\n')
    .filter(Boolean);
  let failed = false;
  for (const lockfile of lockfiles) {
    const { runtime, development } = inspect(JSON.parse(readFileSync(resolve(root, lockfile), 'utf8')));
    const note = development.length ? ` (${development.length} development-only to review)` : '';
    console.log(`${runtime.length ? 'FAIL' : 'ok  '} ${lockfile}${note}`);
    for (const line of development) console.log(`       dev      ${line}`);
    for (const line of runtime) console.log(`       RUNTIME  ${line}`);
    failed ||= runtime.length > 0;
  }
  process.exit(failed ? 1 : 0);
}
