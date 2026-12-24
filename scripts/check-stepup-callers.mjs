#!/usr/bin/env node
// Fails when a portal calls a route that demands step-up without sending the proof. Such a button is refused by
// the backend on every click, and the portals' unit tests cannot see it: they mock the backend.
//
//   node scripts/check-stepup-callers.mjs
//
// Which routes demand what comes from the two generated pages (CI keeps them current):
//   docs/compliance/step-up-matrix.md   step-up, second approver, and the conditional DualControlGate routes
//   docs/platform/api-routes.md         every route, so that a URL is matched to the most specific one
//
// Every `HttpClient` call in the portals is parsed with the TypeScript compiler. A route that needs step-up wants
// an `Authorization` header, one that needs (or may need) a second approver also `X-Dual-Control-Token`; both are
// looked for in whatever builds the call's `headers`. A URL that cannot be resolved to a known route fails the
// check too: skipping it would report success for something nobody looked at.
//
// Needs TypeScript from a portal's node_modules (`npm ci` in frontend-operator).

import { readdirSync, readFileSync, existsSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, posix, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ANY = '\u0000'; // the part of a URL whose value is only known at run time
const API = '/api/v1';
const VERBS = { get: 1, head: 1, delete: 1, post: 2, put: 2, patch: 2 }; // verb -> index of the options argument

/** Rows of the two generated pages. Throws when the matrix does not parse completely. */
export function parseRoutes(matrix, routeIndex) {
  const routes = new Map();
  const route = (method, path) => {
    const key = `${method} ${path}`;
    if (!routes.has(key)) routes.set(key, { method, path, segments: path.split('/'), stepUp: false, second: false });
    return routes.get(key);
  };
  for (const [, method, path] of routeIndex.matchAll(/^\| ([A-Z]+) \| `(\/[^`]*)` \|/gm)) route(method, path);

  let annotated = 0;
  for (const [, method, path, second] of matrix.matchAll(
    /^\| `([A-Z]+) (\/[^`]*)` \| `[^`]+` \| \d+ \| (yes|no) \|/gm)) {
    const r = route(method, path);
    r.stepUp = true;
    r.second ||= second === 'yes';
    annotated++;
  }
  const declared = Number(/^(\d+) annotated routes/m.exec(matrix)?.[1]);
  if (!annotated || annotated !== declared) {
    throw new Error(`step-up matrix: parsed ${annotated} rows, the page declares ${declared}`);
  }
  for (const [, method, path] of matrix.matchAll(/^\| `[A-Z0-9_]+` \| `([A-Z]+) (\/[^`]*)` \| yes/gm)) {
    const r = route(method, path);
    r.stepUp = true;
    r.second = true;
  }
  return [...routes.values()];
}

/** The routes a call with this URL pattern can reach: the most specific ones, as Spring would pick. */
function matching(routes, method, url) {
  const segments = url.split('/');
  let best = Infinity;
  let found = [];
  for (const r of routes) {
    if (r.method !== method || r.segments.length !== segments.length) continue;
    let guessed = 0; // run-time parts that would have to equal a fixed word of the route
    const fits = r.segments.every((expected, i) => {
      const actual = segments[i];
      if (/^\{.*\}$/.test(expected)) return true;
      if (!actual.includes(ANY)) return actual === expected;
      guessed++;
      const pattern = actual.split(ANY).map((p) => p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('.*');
      return new RegExp(`^${pattern}$`).test(expected);
    });
    if (!fits || guessed > best) continue;
    if (guessed < best) found = [];
    best = guessed;
    found.push(r);
  }
  return found;
}

/** `sources` maps a repository-relative path to its text. Returns the problems and what was looked at. */
export function check({ ts, sources, routes }) {
  const parsed = new Map();
  const sourceFile = (path) => {
    if (!parsed.has(path) && sources.has(path)) {
      parsed.set(path, ts.createSourceFile(path, sources.get(path), ts.ScriptTarget.Latest, true));
    }
    return parsed.get(path);
  };

  const enclosing = (node, test) => {
    for (let n = node.parent; n; n = n.parent) if (test(n)) return n;
    return undefined;
  };

  const find = (root, test) => {
    let hit;
    const visit = (n) => {
      if (hit) return;
      if (test(n)) hit = n;
      else ts.forEachChild(n, visit);
    };
    ts.forEachChild(root, visit);
    return hit;
  };

  const named = (name) => (n) => n.name && ts.isIdentifier(n.name) && n.name.text === name;

  /** The declaration an identifier stands for: a local, a parameter, a top-level one, or a relative import. */
  function declarationOf(identifier) {
    const name = identifier.text;
    for (let scope = identifier.parent; scope; scope = scope.parent) {
      if (ts.isFunctionLike(scope)) {
        const parameter = scope.parameters.find(named(name));
        if (parameter) return parameter;
      }
      if (ts.isBlock(scope) || ts.isSourceFile(scope)) {
        for (const statement of scope.statements) {
          if (ts.isVariableStatement(statement)) {
            const variable = statement.declarationList.declarations.find(named(name));
            if (variable) return variable;
          } else if ((ts.isFunctionDeclaration(statement) || ts.isClassDeclaration(statement)) && named(name)(statement)) {
            return statement;
          }
        }
      }
    }
    return imported(identifier.getSourceFile(), name);
  }

  function imported(file, name) {
    for (const statement of file.statements) {
      if (!ts.isImportDeclaration(statement)) continue;
      const bindings = statement.importClause?.namedBindings;
      if (!bindings || !ts.isNamedImports(bindings)) continue;
      const binding = bindings.elements.find((e) => e.name.text === name);
      const from = statement.moduleSpecifier.text;
      if (!binding || !from.startsWith('.')) continue;
      const base = posix.join(posix.dirname(file.fileName), from);
      const target = sourceFile(`${base}.ts`) ?? sourceFile(`${base}/index.ts`);
      const wanted = (binding.propertyName ?? binding.name).text;
      return target && find(target, (n) => (ts.isFunctionDeclaration(n) || ts.isVariableDeclaration(n)
        || ts.isClassDeclaration(n)) && named(wanted)(n));
    }
    return undefined;
  }

  /** The member of the class around `node`, for `this.name`; a `private x: T` constructor parameter counts. */
  const member = (node, name) => {
    const owner = enclosing(node, ts.isClassDeclaration);
    return owner?.members.find(named(name))
      ?? owner?.members.find(ts.isConstructorDeclaration)?.parameters.find(named(name));
  };

  /** Every call in the portals that can hand `parameter` its value. */
  function argumentsFor(parameter) {
    const owner = parameter.parent;
    const index = owner.parameters.indexOf(parameter);
    const type = ts.isConstructorDeclaration(owner) ? owner.parent : undefined;
    const name = type ? type.name?.text : owner.name?.getText();
    if (!name) return [];
    const isMethod = ts.isMethodDeclaration(owner);
    const calls = [];
    const visit = (n) => {
      if (type) {
        if (ts.isNewExpression(n) && n.expression.getText() === name) calls.push(n);
        if (ts.isCallExpression(n) && n.expression.kind === ts.SyntaxKind.SuperKeyword
          && enclosing(n, ts.isClassDeclaration)?.heritageClauses?.some(
            (h) => h.types.some((t) => t.expression.getText() === name))) calls.push(n);
      } else if (ts.isCallExpression(n)) {
        const callee = n.expression;
        if (isMethod ? ts.isPropertyAccessExpression(callee) && callee.name.text === name
          && callee.expression.kind === ts.SyntaxKind.ThisKeyword
          : ts.isIdentifier(callee) && callee.text === name) calls.push(n);
      }
      ts.forEachChild(n, visit);
    };
    if (isMethod) visit(owner.parent);
    else for (const path of sources.keys()) visit(sourceFile(path));
    return calls.map((call) => call.arguments?.[index]).filter(Boolean);
  }

  function parameterValues(parameter, depth) {
    const declared = literalsOf(parameter.type);
    if (declared) return declared;
    const passed = argumentsFor(parameter).flatMap((a) => values(a, new Map(), depth + 1));
    return passed.length ? [...new Set(passed)] : [ANY];
  }

  /** The function or method a call goes to, when it is one of ours. */
  function calleeOf(call) {
    const callee = call.expression;
    if (ts.isIdentifier(callee)) return declarationOf(callee);
    if (!ts.isPropertyAccessExpression(callee)) return undefined;
    if (callee.expression.kind === ts.SyntaxKind.ThisKeyword) return member(call, callee.name.text);
    if (ts.isIdentifier(callee.expression)) {
      const owner = declarationOf(callee.expression);
      if (owner && ts.isClassDeclaration(owner)) return owner.members.find(named(callee.name.text));
    }
    return undefined;
  }

  const combine = (left, right) => left.flatMap((l) => right.map((r) => l + r)).slice(0, 32);

  /** Every value the expression can have, with ANY for what is only known at run time. */
  function values(node, bound = new Map(), depth = 0) {
    if (!node || depth > 8) return [ANY];
    const next = (n, b = bound) => values(n, b, depth + 1);
    if (ts.isStringLiteralLike(node) || ts.isNumericLiteral(node)) return [node.text];
    if (ts.isTemplateExpression(node)) {
      return node.templateSpans.reduce(
        (all, span) => combine(combine(all, next(span.expression)), [span.literal.text]), [node.head.text]);
    }
    if (ts.isParenthesizedExpression(node) || ts.isAsExpression(node) || ts.isNonNullExpression(node)) {
      return next(node.expression);
    }
    if (ts.isConditionalExpression(node)) return [...next(node.whenTrue), ...next(node.whenFalse)];
    if (ts.isBinaryExpression(node)) {
      const operator = node.operatorToken.kind;
      if (operator === ts.SyntaxKind.PlusToken) return combine(next(node.left), next(node.right));
      if (operator === ts.SyntaxKind.QuestionQuestionToken || operator === ts.SyntaxKind.BarBarToken) {
        return [...next(node.left), ...next(node.right)];
      }
      return [ANY];
    }
    if (ts.isPropertyAccessExpression(node)) {
      if (node.getText() === 'environment.apiUrl') return [API];
      if (node.expression.kind === ts.SyntaxKind.ThisKeyword) {
        const found = member(node, node.name.text);
        if (found && ts.isParameter(found)) return parameterValues(found, depth);
        return next(found?.initializer, new Map());
      }
      return [ANY];
    }
    if (ts.isIdentifier(node)) {
      if (bound.has(node.text)) return bound.get(node.text);
      const declaration = declarationOf(node);
      if (declaration && ts.isVariableDeclaration(declaration)) return next(declaration.initializer);
      if (declaration && ts.isParameter(declaration)) return parameterValues(declaration, depth);
      return [ANY];
    }
    if (ts.isCallExpression(node)) {
      const target = calleeOf(node);
      const body = target?.body;
      if (!body) return [ANY];
      const result = ts.isBlock(body) ? find(body, ts.isReturnStatement)?.expression : body;
      const parameters = new Map(target.parameters.map((p, i) => [p.name.getText(),
        node.arguments[i] ? next(node.arguments[i]) : [ANY]]));
      return next(result, parameters);
    }
    return [ANY];
  }

  /** `'enable' | 'disable'`, written out or behind a type alias of the same file. */
  function literalsOf(type) {
    if (!type) return undefined;
    if (ts.isTypeReferenceNode(type)) {
      const alias = find(type.getSourceFile(), (n) => ts.isTypeAliasDeclaration(n) && named(type.typeName.getText())(n));
      return literalsOf(alias?.type);
    }
    const types = ts.isUnionTypeNode(type) ? type.types : [type];
    return types.every((t) => ts.isLiteralTypeNode(t) && ts.isStringLiteralLike(t.literal))
      ? types.map((t) => t.literal.text) : undefined;
  }

  /** The source text of everything that takes part in building `node`: what names the headers it sets. */
  function headerText(node, seen = new Set()) {
    if (!node || seen.has(node)) return '';
    seen.add(node);
    let text = node.getText();
    const visit = (n) => {
      if (ts.isCallExpression(n)) {
        const target = calleeOf(n);
        if (target?.body) text += headerText(target.body, seen);
      }
      if (ts.isIdentifier(n) && !(ts.isPropertyAccessExpression(n.parent) && n.parent.name === n)) {
        const declaration = declarationOf(n);
        if (declaration && ts.isVariableDeclaration(declaration)) {
          // A local may be completed after its declaration (`headers = headers.set(..)`): read the function.
          const scope = enclosing(declaration, ts.isFunctionLike);
          text += scope ? headerText(scope, seen) : headerText(declaration.initializer, seen);
        }
      }
      ts.forEachChild(n, visit);
    };
    visit(node);
    return text;
  }

  /** What is passed as `headers` in the options argument. */
  function headersOf(options) {
    if (!options) return [];
    if (!ts.isObjectLiteralExpression(options)) return [options];
    return options.properties.flatMap((p) => {
      if (ts.isSpreadAssignment(p)) return [p.expression];
      if (p.name?.getText() !== 'headers') return [];
      return [ts.isShorthandPropertyAssignment(p) ? p.name : p.initializer];
    });
  }

  function httpClientsOf(file) {
    const names = new Set();
    const visit = (n) => {
      if ((ts.isPropertyDeclaration(n) || ts.isParameter(n) || ts.isVariableDeclaration(n))
        && (n.type?.getText() === 'HttpClient' || n.initializer?.getText() === 'inject(HttpClient)')) {
        names.add(n.name.getText());
      }
      ts.forEachChild(n, visit);
    };
    visit(file);
    return names;
  }

  const problems = [];
  const sites = []; // every resolved call, for checks that look at more than the headers
  let calls = 0;
  let protectedCalls = 0;

  for (const path of [...sources.keys()].sort()) {
    const file = sourceFile(path);
    const clients = httpClientsOf(file);
    if (!clients.size) continue;
    const visit = (node) => {
      ts.forEachChild(node, visit);
      if (!ts.isCallExpression(node) || !ts.isPropertyAccessExpression(node.expression)) return;
      const receiver = node.expression.expression;
      const receiverName = ts.isPropertyAccessExpression(receiver)
        && receiver.expression.kind === ts.SyntaxKind.ThisKeyword ? receiver.name.text
        : ts.isIdentifier(receiver) ? receiver.text : undefined;
      if (!clients.has(receiverName)) return;

      const report = (message) => problems.push(
        { path, line: file.getLineAndCharacterOfPosition(node.getStart()).line + 1, message });
      const verb = node.expression.name.text;
      if (!(verb in VERBS)) return report(`http.${verb}() is not checked; call get, post, put, patch or delete`);
      calls++;
      const method = verb.toUpperCase();
      const options = node.arguments[VERBS[verb]];
      let needsStepUp = false;
      let needsSecond = false;
      let route;

      const urls = values(node.arguments[0]).map((value) => value.split('?')[0]);
      sites.push({ path, start: node.getStart(), method, urls: urls.filter((url) => url.startsWith(API)) });
      for (const url of urls) {
        if (!url.startsWith(API)) {
          if (url.startsWith(ANY)) report(`cannot tell which route ${method} ${node.arguments[0].getText()} calls`);
          continue; // a static file or another service
        }
        const candidates = matching(routes, method, url);
        if (!candidates.length) {
          report(`${method} ${url.replaceAll(ANY, '{…}')} matches no route in docs/platform/api-routes.md`);
          continue;
        }
        for (const r of candidates) {
          if (!r.stepUp) continue;
          needsStepUp = true;
          needsSecond ||= r.second;
          route = r;
        }
      }
      if (!needsStepUp) return;
      protectedCalls++;
      const headers = headersOf(options).map((h) => headerText(h)).join('\n');
      const missing = [];
      if (!headers.includes('Authorization')) missing.push('the step-up token (Authorization)');
      if (needsSecond && !headers.includes('X-Dual-Control-Token')) missing.push('the second approval (X-Dual-Control-Token)');
      if (missing.length) report(`${route.method} ${route.path} is called without ${missing.join(' and ')}`);
    };
    visit(file);
  }
  return { problems, calls, protectedCalls, sites };
}

export function sourcesUnder(root, directories) {
  const sources = new Map();
  const walk = (directory) => {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      const path = join(directory, entry.name);
      if (entry.isDirectory()) {
        if (entry.name !== 'node_modules') walk(path);
      } else if (/\.ts$/.test(entry.name) && !/\.(spec|d)\.ts$/.test(entry.name)) {
        sources.set(relative(root, path), readFileSync(path, 'utf8'));
      }
    }
  };
  for (const directory of directories) if (existsSync(join(root, directory))) walk(join(root, directory));
  return sources;
}

function main() {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const ts = createRequire(join(root, 'frontend-operator/package.json'))('typescript');
  const read = (path) => readFileSync(join(root, path), 'utf8');
  const routes = parseRoutes(read('docs/compliance/step-up-matrix.md'), read('docs/platform/api-routes.md'));
  const sources = sourcesUnder(root, ['frontend-operator/src/app', 'frontend-customer/src/app', 'frontend-shared']);
  const { problems, calls, protectedCalls } = check({ ts, sources, routes });
  if (!protectedCalls) problems.push({ path: 'scripts/check-stepup-callers.mjs', line: 1, message: 'found no protected call at all' });
  for (const p of problems) console.error(`${p.path}:${p.line}  ${p.message}`);
  if (problems.length) {
    console.error(`\n${problems.length} portal call(s) would be refused or could not be checked.`);
    process.exit(1);
  }
  console.log(`step-up callers: ${calls} HTTP calls, ${protectedCalls} to step-up routes, all send their proof`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
