#!/usr/bin/env node
// Fails when a portal has a screen that the browser suite's `all-screens` journey does not know about.
//
//   node scripts/check-screen-coverage.mjs
//
// The screens are the routes with a component, read from each portal's app.routes.ts and the route files it loads.
// The journey's list is docs/scripts/screens.mjs.
//
// Needs `npm ci` in frontend-operator (for the TypeScript compiler).

import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, posix, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

/** The routes of `entry` that render a component, following `children` and `loadChildren`, sorted. */
export function screenRoutes({ ts, read, entry }) {
  const found = new Set();
  walkFile(entry, 'routes', '');
  return [...found].sort();

  function walkFile(path, exportName, prefix) {
    const source = ts.createSourceFile(path, read(path), ts.ScriptTarget.Latest, true);
    let array;
    ts.forEachChild(source, (node) => {
      if (!ts.isVariableStatement(node)) return;
      for (const declaration of node.declarationList.declarations) {
        if (declaration.name.getText(source) === exportName) array = declaration.initializer;
      }
    });
    if (!array || !ts.isArrayLiteralExpression(array)) throw new Error(`${path}: no route array ${exportName}`);
    walk(array, path, source, prefix);
  }

  function walk(array, path, source, prefix) {
    for (const route of array.elements) {
      if (!ts.isObjectLiteralExpression(route)) {
        throw new Error(`${path}: a route is not an object literal (${route.getText(source)})`);
      }
      const property = (name) =>
        route.properties.find((p) => ts.isPropertyAssignment(p) && p.name.getText(source) === name)?.initializer;
      const segment = property('path');
      if (!segment || !ts.isStringLiteral(segment)) throw new Error(`${path}: a route has no literal path`);
      if (segment.text === '**' || property('redirectTo')) continue;
      const full = segment.text ? `${prefix}/${segment.text}` : prefix;
      const children = property('children');
      const lazy = property('loadChildren');
      if (children) walk(children, path, source, full);
      else if (lazy) {
        const match = /import\('([^']+)'\)[\s\S]*?\.then\(\s*\(?\s*(\w+)\s*\)?\s*=>\s*\2\.(\w+)/.exec(lazy.getText(source));
        if (!match) throw new Error(`${path}: cannot follow ${lazy.getText(source)}`);
        walkFile(`${posix.join(posix.dirname(path), match[1])}.ts`, match[3], full);
      } else if (property('component') || property('loadComponent')) {
        found.add(full || '/');
      }
    }
  }
}

/** The differences between a portal's routes and the journey's entries for it, as messages. */
export function compare(portal, routes, entries) {
  const listed = new Set(entries.map((e) => e.route));
  return [
    ...routes.filter((r) => !listed.has(r)).map((r) => `${portal}: no entry in docs/scripts/screens.mjs for ${r}`),
    ...entries.filter((e) => !routes.includes(e.route))
      .map((e) => `${portal}: docs/scripts/screens.mjs lists ${e.route}, which no route file declares`),
    ...entries.filter((e) => routes.includes(e.route) && !e.skip && !e.as?.length)
      .map((e) => `${portal}: ${e.route} names no account that opens it (\`as\`) and no reason to skip it`),
  ];
}

async function main() {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const ts = createRequire(join(root, 'frontend-operator/package.json'))('typescript');
  const read = (path) => readFileSync(join(root, path), 'utf8');
  const { screens } = await import(pathToFileURL(join(root, 'docs/scripts/screens.mjs')).href);
  const problems = [];
  let total = 0;
  for (const portal of ['operator', 'customer']) {
    const routes = screenRoutes({ ts, read, entry: `frontend-${portal}/src/app/app.routes.ts` });
    total += routes.length;
    problems.push(...compare(portal, routes, screens[portal]));
  }
  for (const problem of problems) console.error(problem);
  if (problems.length) process.exit(1);
  console.log(`screen coverage: all ${total} screens of both portals are listed`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) await main();
