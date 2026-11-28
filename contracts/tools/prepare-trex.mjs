#!/usr/bin/env node
// Generates contracts/.trex/contracts, the copy of the ERC-3643 (T-REX) sources that `@erc3643/` is
// remapped to.
//
// The pinned ERC-3643 submodule (contracts/lib/erc3643) pins `pragma solidity 0.8.30;` exactly in every
// file. That would force a second compile unit with an old compiler that cannot target this repository's
// EVM version, so the copy relaxes the pragma to `^0.8.30`; nothing else is changed. The submodule itself
// stays untouched, and upstream's own test fixtures (`_testContracts`, which nothing here imports) are
// left out. This script fails if upstream stops matching that assumption, so a submodule bump
// cannot silently compile something different from what was reviewed.
//
// Usage: node tools/prepare-trex.mjs [<erc3643-contracts-dir> <output-contracts-dir>]  (from contracts/)
import { cpSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync, existsSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const UPSTREAM_PRAGMA = 'pragma solidity 0.8.30;';
export const RELAXED_PRAGMA = 'pragma solidity ^0.8.30;';
export const EXCLUDED_DIRECTORY = '_testContracts';
// The unreleased ERC-3643 `develop` branch added this ownership entry point (with its CREATE3 factory).
// A security review in November 2026 rejected it: do not adopt a revision that has it without a new review
// of who can take over ownership of a deployed suite.
export const REJECTED_DECLARATION = /\bfunction\s+postInit\s*\(/;

function solidityFiles(dir) {
  return readdirSync(dir).flatMap((name) => {
    if (name === EXCLUDED_DIRECTORY) return [];
    const path = join(dir, name);
    if (statSync(path).isDirectory()) return solidityFiles(path);
    return path.endsWith('.sol') ? [path] : [];
  });
}

export function prepareTrex(source, target) {
  if (!existsSync(source)) {
    throw new Error(`${source} does not exist; run: git submodule update --init contracts/lib/erc3643`);
  }
  const files = solidityFiles(source);
  if (files.length === 0) {
    throw new Error(`no Solidity files under ${source}; run: git submodule update --init contracts/lib/erc3643`);
  }
  const unexpected = files.filter((file) => {
    const pragmas = readFileSync(file, 'utf8').match(/^pragma solidity [^;]*;/gm) ?? [];
    return pragmas.length !== 1 || pragmas[0] !== UPSTREAM_PRAGMA;
  });
  if (unexpected.length > 0) {
    throw new Error(
      `expected exactly one "${UPSTREAM_PRAGMA}" per file; review these upstream changes first:\n  ` +
        unexpected.join('\n  '),
    );
  }

  const rejected = files.filter((file) => REJECTED_DECLARATION.test(readFileSync(file, 'utf8')));
  if (rejected.length > 0) {
    throw new Error(
      'these sources declare an ownership entry point that failed security review (see REJECTED_DECLARATION):\n  ' +
        rejected.join('\n  '),
    );
  }

  rmSync(target, { recursive: true, force: true });
  cpSync(source, target, { recursive: true, filter: (path) => basename(path) !== EXCLUDED_DIRECTORY });
  for (const file of solidityFiles(target)) {
    writeFileSync(file, readFileSync(file, 'utf8').replace(UPSTREAM_PRAGMA, RELAXED_PRAGMA));
  }
  return files.length;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const [source = join(root, 'lib/erc3643/contracts'), target = join(root, '.trex/contracts')] = process.argv.slice(2);
  try {
    console.log(`prepare-trex: relaxed the pragma in ${prepareTrex(source, target)} files -> ${target}`);
  } catch (error) {
    console.error(`prepare-trex: ${error.message}`);
    process.exit(1);
  }
}
