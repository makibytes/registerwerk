#!/usr/bin/env node
// Fails when a portal's hand-written types disagree with the API: a response field the backend never sends (it shows
// as an empty column or a condition that is never true), or a request field the backend drops (an input that looks
// saved and is not).
//
//   node scripts/check-portal-types.mjs
//
// The API side is backend/src/test/resources/api-schemas.json, which ApiSchemaContractIT keeps equal to the running
// backend. The portal side is every `HttpClient` call: its type argument and, for post, put and patch, the type of the
// body passed to it. Calls found and matched to routes the same way as in check-stepup-callers.mjs.
//
// It also checks table cells: Angular gives a `*matCellDef="let row"` variable no type, so a column that reads a field
// its rows do not have compiles and stays empty. The field is checked against the row type of `[dataSource]`.
//
// Needs `npm ci` in both portals.

import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { check as findCalls, sourcesUnder } from './check-stepup-callers.mjs';

const ANY = '\u0000';
const PORTALS = ['frontend-operator', 'frontend-customer'];
const MAX_DEPTH = 4;
/** Sent as they are: not JSON objects whose fields the backend binds. */
const OPAQUE = new Set(['FormData', 'Blob', 'File', 'URLSearchParams', 'ArrayBuffer', 'Date']);

/** How many parts of `url` only known at run time would have to equal a fixed word of `route`; -1 if it cannot. */
function guesses(url, route) {
  const a = url.split('/');
  const b = route.split('/');
  if (a.length !== b.length) return -1;
  let guessed = 0;
  for (let i = 0; i < a.length; i++) {
    if (/^\{.*\}$/.test(b[i])) continue;
    if (!a[i].includes(ANY)) {
      if (a[i] !== b[i]) return -1;
      continue;
    }
    guessed++;
    const pattern = a[i].split(ANY).map((part) => part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('.*');
    if (!new RegExp(`^${pattern}$`).test(b[i])) return -1;
  }
  return guessed;
}

/** The one route a call reaches, or undefined when there is none or the URL allows several. */
export function routeOf(contract, method, urls) {
  let best = Infinity;
  let found = new Set();
  for (const url of urls) {
    for (const key of Object.keys(contract.routes)) {
      const [verb, path] = key.split(' ');
      if (verb !== method) continue;
      const guessed = guesses(url, path);
      if (guessed < 0 || guessed > best) continue;
      if (guessed < best) found = new Set();
      best = guessed;
      found.add(key);
    }
  }
  return found.size === 1 ? [...found][0] : undefined;
}

/** The contract's routes in the shape check-stepup-callers matches URLs against. */
export function routesOf(contract) {
  return Object.keys(contract.routes).map((key) => {
    const [method, path] = key.split(' ');
    return { method, path, segments: path.split('/'), stepUp: false, second: false };
  });
}

/**
 * `program` holds the portal's sources, `sites` the calls in them as check-stepup-callers reports them (paths relative
 * to `root`). Returns the disagreements and how much was compared.
 */
export function compare({ ts, program, root, sites, contract }) {
  const checker = program.getTypeChecker();
  const problems = [];
  let responses = 0;
  let requests = 0;

  const fieldsOf = (schema) => (typeof schema === 'string' && schema.startsWith('#') ? contract.schemas[schema.slice(1)] : undefined);
  const describe = (schema) => (Array.isArray(schema) ? 'a list' : schema.startsWith('#') ? 'one object' : `a ${schema}`);

  function walk(type, schema, at, report, seen) {
    if (schema === undefined || at.length > MAX_DEPTH) return;
    type = checker.getNonNullableType(type);
    const label = at.join('.') || 'the body';
    if (checker.isArrayType(type)) {
      if (!Array.isArray(schema)) {
        if (fieldsOf(schema)) report(`${label} is typed as a list, the API has ${describe(schema)}`);
        return;
      }
      walk(checker.getTypeArguments(type)[0], schema[0], at, report, seen);
      return;
    }
    if (type.isUnion() || !(type.flags & ts.TypeFlags.Object || type.isIntersection())) return;
    if (OPAQUE.has(type.symbol?.name)) return;
    const members = type.getProperties();
    if (!members.length) return; // Record<...>, {}: nothing declared
    if (Array.isArray(schema)) {
      report(`${label} is typed as one object, the API has a list`);
      return;
    }
    const fields = fieldsOf(schema);
    if (!fields) return; // free-form on the backend
    const key = `${checker.typeToString(type)} ${at.join('.')}`;
    if (seen.has(key)) return;
    seen.add(key);
    for (const member of members) {
      const name = member.getName();
      if (!Object.hasOwn(fields, name)) {
        report(`${[...at, name].join('.')} (in ${checker.typeToString(type).slice(0, 60)}) is not part of it`);
        continue;
      }
      walk(checker.getTypeOfSymbol(member), fields[name], [...at, name], report, seen);
    }
  }

  const byFile = new Map();
  for (const site of sites) byFile.set(site.path, [...(byFile.get(site.path) ?? []), site]);

  for (const [path, inFile] of byFile) {
    const file = program.getSourceFile(join(root, path));
    if (!file) continue;
    const nodes = new Map();
    const visit = (node) => {
      if (ts.isCallExpression(node)) nodes.set(node.getStart(), [...(nodes.get(node.getStart()) ?? []), node]);
      ts.forEachChild(node, visit);
    };
    visit(file);

    for (const site of inFile) {
      // `this.http.get<T>(..).pipe(..)` starts where the HTTP call does: take the call on the client itself.
      const node = nodes.get(site.start)?.find((n) => ts.isPropertyAccessExpression(n.expression)
        && n.expression.name.text === site.method.toLowerCase());
      const route = node && routeOf(contract, site.method, site.urls);
      if (!route) continue;
      const line = file.getLineAndCharacterOfPosition(site.start).line + 1;
      const reporter = (side) => (message) => problems.push({ path, line, message: `${route} ${side}: ${message}` });
      const schemas = contract.routes[route];

      if (node.typeArguments && schemas.response !== undefined) {
        responses++;
        walk(checker.getTypeFromTypeNode(node.typeArguments[0]), schemas.response, [], reporter('response'), new Set());
      }
      if (['POST', 'PUT', 'PATCH'].includes(site.method) && schemas.request !== undefined) {
        let body = node.arguments[1];
        while (body && (ts.isAsExpression(body) || ts.isParenthesizedExpression(body))) body = body.expression;
        if (body) {
          requests++;
          walk(checker.getTypeAtLocation(body), schemas.request, [], reporter('request'), new Set());
        }
      }
    }
  }
  return { problems, responses, requests };
}

/** The element type of what a table is fed: an array, a signal or observable of one, or a MatTableDataSource. */
function rowType(ts, checker, type) {
  if (!type) return undefined;
  type = checker.getNonNullableType(type);
  const [call] = type.getCallSignatures();
  if (call) return rowType(ts, checker, call.getReturnType());
  let row;
  if (checker.isArrayType(type)) row = checker.getTypeArguments(type)[0];
  else if (/DataSource$/.test(type.symbol?.name ?? '')) row = checker.getTypeArguments(type)[0];
  if (!row || row.flags & (ts.TypeFlags.Any | ts.TypeFlags.Unknown)) return undefined;
  return row;
}

/** Reads in the table cells of the inline templates in `program` that the table's row type does not have. */
export function tableReads({ ts, program, root }) {
  const checker = program.getTypeChecker();
  const problems = [];
  let cells = 0;

  for (const file of program.getSourceFiles()) {
    if (file.isDeclarationFile || relative(root, file.fileName).startsWith('..') || /node_modules/.test(file.fileName)) {
      continue;
    }
    const visit = (node) => {
      ts.forEachChild(node, visit);
      if (!ts.isClassDeclaration(node)) return;
      const component = ts.getDecorators(node)?.map((d) => d.expression)
        .find((e) => ts.isCallExpression(e) && e.expression.getText(file) === 'Component');
      const template = component?.arguments[0]?.properties
        ?.find((property) => property.name?.getText(file) === 'template')?.initializer;
      if (!template) return;
      const text = template.getText(file);
      const instance = checker.getTypeAtLocation(node);

      for (const table of text.matchAll(/<table\b[^>]*\[dataSource\]="([\w.]+)(?:\(\))?"[\s\S]*?<\/table>/g)) {
        // `items`, `items()` or `section.data`; anything else (a template variable) stays unchecked.
        let source = instance;
        for (const name of table[1].split('.')) {
          const member = source && checker.getNonNullableType(source).getProperty(name);
          source = member && checker.getTypeOfSymbol(member);
        }
        const row = rowType(ts, checker, source);
        if (!row) continue;
        for (const cell of table[0].matchAll(/<td\b[^>]*\*matCellDef="let (\w+)[^"]*"[\s\S]*?<\/td>/g)) {
          cells++;
          for (const read of cell[0].matchAll(new RegExp(`(?<![\\w.])${cell[1]}\\??\\.(\\w+)`, 'g'))) {
            if (checker.getApparentType(row).getProperty(read[1])) continue;
            const at = template.getStart(file) + table.index + cell.index + read.index;
            problems.push({
              path: relative(root, file.fileName),
              line: file.getLineAndCharacterOfPosition(at).line + 1,
              message: `column reads ${read[1]}, which ${checker.typeToString(row).slice(0, 60)} does not have`,
            });
          }
        }
      }
    };
    visit(file);
  }
  return { problems, cells };
}

function main() {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const ts = createRequire(join(root, 'frontend-operator/package.json'))('typescript');
  const contract = JSON.parse(readFileSync(join(root, 'backend/src/test/resources/api-schemas.json'), 'utf8'));
  const routes = routesOf(contract);

  const problems = [];
  let responses = 0;
  let requests = 0;
  let cells = 0;
  for (const portal of PORTALS) {
    const { sites } = findCalls({ ts, sources: sourcesUnder(root, [`${portal}/src/app`, 'frontend-shared']), routes });
    const config = ts.getParsedCommandLineOfConfigFile(join(root, portal, 'tsconfig.app.json'), {},
      { ...ts.sys, onUnRecoverableConfigFileDiagnostic: (d) => { throw new Error(String(d.messageText)); } });
    const program = ts.createProgram(config.fileNames, config.options);
    const result = compare({ ts, program, root, sites, contract });
    problems.push(...result.problems.filter((p) => !relative(portal, p.path).startsWith('..')));
    responses += result.responses;
    requests += result.requests;
    const tables = tableReads({ ts, program, root });
    problems.push(...tables.problems.filter((p) => !problems.some((q) => q.path === p.path && q.line === p.line)));
    cells += tables.cells;
  }

  if (!responses || !requests || !cells) problems.push({ path: 'scripts/check-portal-types.mjs', line: 1, message: 'compared nothing' });
  for (const p of problems) console.error(`${p.path}:${p.line}  ${p.message}`);
  if (problems.length) {
    console.error(`\n${problems.length} disagreement(s) between the portals' types and the API.`);
    process.exit(1);
  }
  console.log(`portal types: ${responses} responses and ${requests} request bodies agree with the API; `
    + `${cells} table cells read fields their rows have`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
