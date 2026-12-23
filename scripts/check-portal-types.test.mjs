// node --test scripts/check-portal-types.test.mjs   (needs `npm ci` in frontend-operator for TypeScript)
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { check as findCalls } from './check-stepup-callers.mjs';
import { compare, routesOf, tableReads } from './check-portal-types.mjs';

const ts = createRequire(new URL('../frontend-operator/package.json', import.meta.url))('typescript');

const contract = {
  routes: {
    'GET /api/v1/things': { response: '#Page' },
    'GET /api/v1/things/{id}': { response: '#Thing' },
    'PUT /api/v1/things/{id}': { request: '#ThingUpdate', response: '#Thing' },
    'POST /api/v1/things/{id}/approve': { response: '#Thing' },
    'POST /api/v1/things/{id}/reject': { response: '#Verdict' },
    'POST /api/v1/things/upload': { request: '#Upload' },
  },
  schemas: {
    Thing: { id: 'string', name: 'string', tags: ['string'], owner: '#Owner' },
    ThingUpdate: { name: 'string' },
    Owner: { id: 'string' },
    Page: { content: ['#Thing'], totalElements: 'integer' },
    Verdict: { reason: 'string' },
    Upload: { note: 'string' },
  },
};

function programOf(files) {
  const options = { target: ts.ScriptTarget.ES2022, strict: true, experimentalDecorators: true, lib: ['lib.es2022.d.ts', 'lib.dom.d.ts'] };
  const virtual = new Map(Object.entries(files).map(([path, text]) => [`/repo/${path}`, text]));
  const host = ts.createCompilerHost(options);
  const { fileExists, readFile, getSourceFile, directoryExists } = host;
  host.directoryExists = (name) => [...virtual.keys()].some((f) => f.startsWith(`${name}/`)) || directoryExists.call(host, name);
  host.fileExists = (name) => virtual.has(name) || fileExists(name);
  host.readFile = (name) => virtual.get(name) ?? readFile(name);
  host.getSourceFile = (name, ...rest) => (virtual.has(name)
    ? ts.createSourceFile(name, virtual.get(name), ts.ScriptTarget.ES2022, true)
    : getSourceFile.call(host, name, ...rest));
  const program = ts.createProgram([...virtual.keys()], options, host);
  // An unresolved import would turn every type into `any`, which the check skips: a test would pass for nothing.
  const unresolved = program.getSemanticDiagnostics()
    .filter((d) => d.code === 2307 && String(d.messageText.messageText ?? d.messageText).includes("'./"));
  assert.deepEqual(unresolved, []);
  return program;
}

/** The disagreements reported for a service with the class body `members`, using the types in `models`. */
function problemsOf(members, models) {
  const files = {
    'app/models.ts': models,
    'app/things.service.ts': `
      import { HttpClient } from '@angular/common/http';
      import { environment } from '../environments/environment';
      import * as m from './models';
      export class ThingsService {
        private readonly http = inject(HttpClient);
        private readonly base = \`\${environment.apiUrl}/things\`;
        ${members}
      }`,
  };
  const { sites } = findCalls({ ts, sources: new Map(Object.entries(files)), routes: routesOf(contract) });
  return compare({ ts, program: programOf(files), root: '/repo', sites, contract }).problems.map((p) => p.message);
}

const thing = 'export interface Thing { id: string; name?: string | null; tags: string[]; owner?: { id: string } }';

test('types that agree with the API pass, nested and optional ones included', () => {
  assert.deepEqual(problemsOf(`
    get(id: string) { return this.http.get<m.Thing>(\`\${this.base}/\${id}\`); }
    list() { return this.http.get<{ content: m.Thing[] }>(this.base); }
    save(id: string, body: Pick<m.Thing, 'name'>) { return this.http.put<m.Thing>(\`\${this.base}/\${id}\`, body); }
  `, thing), []);
});

test('a response field the API never sends is reported, also inside a list', () => {
  const [problem] = problemsOf('list() { return this.http.get<{ content: m.Thing[] }>(this.base); }',
    'export interface Thing { id: string; totalSupply?: number }');
  assert.match(problem, /GET \/api\/v1\/things response: content\.totalSupply .* is not part of it/);
});

test('a request field the API does not bind is reported', () => {
  const problems = problemsOf(
    'save(id: string, body: Partial<m.Thing>) { return this.http.put<unknown>(`${this.base}/${id}`, body); }', thing);
  assert.deepEqual(problems.map((p) => p.split(' request: ')[1].split(' ')[0]), ['id', 'tags', 'owner']);
});

test('a list typed as one object is reported', () => {
  const [problem] = problemsOf('get(id: string) { return this.http.get<m.Thing[]>(`${this.base}/${id}`); }', thing);
  assert.match(problem, /is typed as a list, the API has one object/);
});

test('a URL that can reach routes of different shapes is left alone, as is a multipart body', () => {
  assert.deepEqual(problemsOf(`
    decide(id: string, verb: 'approve' | 'reject', other: string) {
      return this.http.post<{ nothing: string }>(\`\${this.base}/\${id}/\${other}\`, {});
    }
    upload(body: FormData) { return this.http.post(\`\${this.base}/upload\`, body); }
  `, thing), []);
});

test('a table column that reads a field its row does not have is reported', () => {
  const program = programOf({
    'app/list.component.ts': `
      declare function Component(metadata: unknown): ClassDecorator;
      interface Row { name: string }
      @Component({ template: \`
        <table mat-table [dataSource]="section.data">
          <td mat-cell *matCellDef="let row">{{ row.name }} {{ row.jurisdiction ?? '' }}</td>
        </table>\` })
      export class ListComponent { section: { data: Row[] } = { data: [] }; }`,
  });
  const { problems, cells } = tableReads({ ts, program, root: '/repo' });
  assert.equal(cells, 1);
  assert.equal(problems.length, 1);
  assert.match(problems[0].message, /column reads jurisdiction, which Row does not have/);
});
