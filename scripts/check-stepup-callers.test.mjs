// node --test scripts/check-stepup-callers.test.mjs   (needs `npm ci` in frontend-operator for TypeScript)
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { check, parseRoutes } from './check-stepup-callers.mjs';

const ts = createRequire(new URL('../frontend-operator/package.json', import.meta.url))('typescript');

const routeIndex = `
| POST | \`/api/v1/things\` | REGISTRY_ADMIN | S |
| POST | \`/api/v1/things/{id}/export\` | REGISTRY_ADMIN | S+4 |
| POST | \`/api/v1/things/{id}/enable\` | REGISTRY_ADMIN | S+4 |
| POST | \`/api/v1/things/{id}/rename\` | REGISTRY_ADMIN |  |
| POST | \`/api/v1/things/{id}/classify\` | REGISTRY_ADMIN | S |
| GET | \`/api/v1/things/{id}\` | REGISTRY_ADMIN |  |
| GET | \`/api/v1/things/export\` | REGISTRY_ADMIN | S |
`;
const matrix = `
5 annotated routes, 4 distinct reasons

| \`POST /api/v1/things\` | \`CREATE\` | 10 | no | n/a | REGISTRY_ADMIN | \`C.create\` |
| \`POST /api/v1/things/{id}/export\` | \`EXPORT\` | 10 | yes | yes | REGISTRY_ADMIN | \`C.export\` |
| \`POST /api/v1/things/{id}/enable\` | \`ENABLE\` | 10 | yes | yes | REGISTRY_ADMIN | \`C.enable\` |
| \`POST /api/v1/things/{id}/classify\` | \`CLASSIFY\` | 10 | no | n/a | REGISTRY_ADMIN | \`C.classify\` |
| \`GET /api/v1/things/export\` | \`DUMP\` | 10 | no | n/a | REGISTRY_ADMIN | \`C.dump\` |

| \`CLASSIFY_DOWN\` | \`POST /api/v1/things/{id}/classify\` | yes | a downgrade |
`;
const routes = parseRoutes(matrix, routeIndex);

const headers = `
import { HttpHeaders } from '@angular/common/http';
export function both(tokens: any) {
  return new HttpHeaders({ Authorization: tokens.stepUpToken, 'X-Dual-Control-Token': tokens.dualControlToken });
}
`;

/** The problems reported for a service whose class body is `members`. */
function problemsOf(members, extra = {}) {
  const sources = new Map(Object.entries({
    'app/headers.ts': headers,
    'app/things.service.ts': `
      import { HttpClient, HttpHeaders } from '@angular/common/http';
      import { environment } from '../environments/environment';
      import { both } from './headers';
      export class ThingsService {
        private readonly http = inject(HttpClient);
        private readonly base = \`\${environment.apiUrl}/things\`;
        ${members}
      }`,
    ...extra,
  }));
  return check({ ts, sources, routes }).problems.map((p) => p.message);
}

test('a call without headers on a step-up route is reported', () => {
  assert.match(problemsOf('create() { return this.http.post(this.base, {}); }')[0],
    /POST \/api\/v1\/things is called without the step-up token/);
});

test('the step-up token alone is not enough where a second person has to approve', () => {
  const found = problemsOf(`export(id: string, token: string) {
    return this.http.post(\`\${this.base}/\${id}/export\`, {}, { headers: new HttpHeaders({ Authorization: token }) });
  }`);
  assert.equal(found.length, 1);
  assert.match(found[0], /without the second approval/);
  assert.doesNotMatch(found[0], /step-up token/);
});

test('headers built by an imported helper, a local or a private method count', () => {
  assert.deepEqual(problemsOf(`
    one(id: string, tokens: any) { return this.http.post(\`\${this.base}/\${id}/export\`, {}, { headers: both(tokens) }); }
    two(id: string, tokens: any) {
      const headers = both(tokens);
      return this.http.post(\`\${this.base}/\${id}/export\`, {}, { headers });
    }
    three(id: string, t: string) {
      let headers = new HttpHeaders({ Authorization: t });
      headers = headers.set('X-Dual-Control-Token', t);
      return this.http.post(this.base + '/' + id + '/export?full=true', {}, { headers });
    }
    four(t: string) { return this.http.post(this.base, {}, this.options(t)); }
    private options(t: string) { return { headers: new HttpHeaders({ Authorization: t }) }; }
  `), []);
});

test('an options object without headers is not proof', () => {
  assert.equal(problemsOf('create() { return this.http.post(this.base, {}, { responseType: "text" }); }').length, 1);
});

test('a route that may need a second approver must be able to send one', () => {
  const found = problemsOf(`classify(id: string, t: string) {
    return this.http.post(\`\${this.base}/\${id}/classify\`, {}, { headers: new HttpHeaders({ Authorization: t }) });
  }`);
  assert.match(found[0], /without the second approval/);
});

test('a URL handed to a helper is followed back to the callers', () => {
  const found = problemsOf(`
    rename(id: string) { return this.send(\`\${this.base}/\${id}/rename\`); }
    export(id: string) { return this.send(\`\${this.base}/\${id}/export\`); }
    private send(url: string) { return this.http.post(url, {}); }
  `);
  assert.equal(found.length, 1);
  assert.match(found[0], /things\/\{id\}\/export/);
});

test('a base URL passed through a subclass constructor is followed', () => {
  const found = problemsOf('', {
    'app/client.ts': `
      import { HttpClient } from '@angular/common/http';
      export class Client {
        constructor(private readonly http: HttpClient, private readonly baseUrl: string) {}
        create() { return this.http.post(this.baseUrl, {}); }
      }`,
    'app/client.service.ts': `
      import { environment } from '../environments/environment';
      import { Client } from './client';
      export class ClientService extends Client {
        constructor() { super(inject(HttpClient), \`\${environment.apiUrl}/things\`); }
      }`,
  });
  assert.equal(found.length, 1);
  assert.match(found[0], /POST \/api\/v1\/things is called without/);
});

test('a variable last segment counts as every word it can be', () => {
  assert.match(problemsOf("act(id: string, action: string) { return this.http.post(`${this.base}/${id}/${action}`, {}); }")[0],
    /is called without/);
  assert.deepEqual(problemsOf(
    "act(id: string, action: 'rename') { return this.http.post(`${this.base}/${id}/${action}`, {}); }"), []);
});

test('an ID is not mistaken for a fixed word of another route', () => {
  assert.deepEqual(problemsOf('get(id: string) { return this.http.get(`${this.base}/${id}`); }'), []);
  assert.equal(problemsOf('dump() { return this.http.get(`${this.base}/export`); }').length, 1);
});

test('what cannot be resolved or does not exist fails instead of passing silently', () => {
  assert.match(problemsOf('a(url: string) { return this.http.post(url, {}); }')[0], /cannot tell which route/);
  assert.match(problemsOf('b() { return this.http.post(`${this.base}/nowhere/else`, {}); }')[0], /matches no route/);
  assert.match(problemsOf('c() { return this.http.request("POST", this.base); }')[0], /is not checked/);
});

test('a matrix that does not parse completely is an error', () => {
  assert.throws(() => parseRoutes(matrix.replace('5 annotated', '6 annotated'), routeIndex), /parsed 5 rows/);
});
