// node --test scripts/check-screen-coverage.test.mjs   (needs `npm ci` in frontend-operator for TypeScript)
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { compare, screenRoutes } from './check-screen-coverage.mjs';

const ts = createRequire(new URL('../frontend-operator/package.json', import.meta.url))('typescript');

const files = {
  'app/app.routes.ts': `
    export const routes: Routes = [
      {
        path: '',
        component: Shell,
        children: [
          { path: '', redirectTo: 'dashboard', pathMatch: 'full' },
          { path: 'dashboard', loadComponent: () => import('./features/dashboard').then((m) => m.Dashboard) },
          { path: 'assets', loadChildren: () => import('./features/assets.routes').then((m) => m.ASSET_ROUTES) },
        ],
      },
      { path: 'login', loadComponent: () => import('./login').then((m) => m.Login) },
      { path: '**', redirectTo: '' },
    ];`,
  'app/features/assets.routes.ts': `
    export const ASSET_ROUTES: Routes = [
      { path: '', component: List },
      { path: ':id/edit', canActivate: [guard], loadComponent: () => import('./edit').then((m) => m.Edit) },
    ];`,
};
const read = (path) => {
  assert.ok(path in files, `unexpected file ${path}`);
  return files[path];
};

test('finds every screen through nested children and lazy route files, without redirects and wildcards', () => {
  assert.deepEqual(screenRoutes({ ts, read, entry: 'app/app.routes.ts' }),
    ['/assets', '/assets/:id/edit', '/dashboard', '/login']);
});

test('reports a route without a screen entry and an entry without a route', () => {
  assert.deepEqual(compare('portal', ['/a', '/b'], [{ route: '/b', as: ['admin'] }, { route: '/gone' }]), [
    'portal: no entry in docs/scripts/screens.mjs for /a',
    'portal: docs/scripts/screens.mjs lists /gone, which no route file declares',
  ]);
});

test('an entry needs someone to open it, or a reason why nobody does', () => {
  assert.deepEqual(
    compare('portal', ['/a', '/b', '/c'], [{ route: '/a' }, { route: '/b', as: [], shows: 'B' }, { route: '/c', skip: 'why' }]),
    ['portal: /a names no account that opens it (`as`) and no reason to skip it',
      'portal: /b names no account that opens it (`as`) and no reason to skip it']);
});

test('refuses a route file it cannot read completely', () => {
  const spread = { 'app/app.routes.ts': 'export const routes: Routes = [...OTHER];' };
  assert.throws(() => screenRoutes({ ts, read: (p) => spread[p], entry: 'app/app.routes.ts' }), /not an object literal/);
});
