import { Routes } from '@angular/router';
import { authGuard, changePasswordGuard } from './core/auth/auth.guard';
import { roleGuard } from './core/auth/role.guard';
import { lendingFeatureGuard } from './core/feature/lending-feature.guard';
import { repoDeskFeatureGuard } from './core/feature/repo-desk-feature.guard';
import { ShellComponent } from './layout/shell/shell.component';

export const routes: Routes = [
  // Public — onboarding (no auth required)
  {
    path: 'onboarding',
    loadChildren: () => import('./features/onboarding-setup/onboarding-setup.routes').then(m => m.ONBOARDING_SETUP_ROUTES)
  },
  {
    path: 'register/:token',
    loadComponent: () => import('./core/auth/register-account.component').then(m => m.RegisterAccountComponent)
  },
  {
    path: 'reset-password/:token',
    loadComponent: () => import('./core/auth/reset-password.component').then(m => m.ResetPasswordComponent)
  },
  // Admin impersonation handoff — public, no auth guard (token arrives in URL fragment)
  {
    path: 'admin/handoff',
    loadComponent: () => import('./features/admin-handoff/handoff.component').then(m => m.HandoffComponent)
  },
  // Public — check a printed register statement (no auth required)
  {
    path: 'verify-statement',
    loadComponent: () => import('./features/verify-statement/verify-statement.component').then(m => m.VerifyStatementComponent)
  },
  // Authenticated shell
  {
    path: '',
    component: ShellComponent,
    canActivate: [authGuard],
    children: [
      { path: '', redirectTo: 'dashboard', pathMatch: 'full' },
      {
        path: 'dashboard',
        loadComponent: () => import('./features/dashboard/dashboard.component').then(m => m.DashboardComponent)
      },
      {
        path: 'positions',
        loadComponent: () => import('./features/positions/positions.component').then(m => m.PositionsComponent)
      },
      {
        path: 'key-migration',
        canActivate: [roleGuard(['COMPANY_ADMIN', 'INVESTOR'])],
        loadComponent: () => import('./features/key-migration/key-migration.component').then(m => m.KeyMigrationComponent)
      },
      {
        path: 'statements',
        canActivate: [roleGuard(['INVESTOR', 'COMPANY_ADMIN', 'REGISTRY_ADMIN'])],
        loadComponent: () => import('./features/statements/statements.component').then(m => m.StatementsComponent)
      },
      {
        path: 'connections',
        canActivate: [roleGuard(['ISSUER', 'INVESTOR', 'COMPANY_ADMIN', 'REGISTRY_ADMIN'])],
        loadComponent: () => import('./features/connections/connections.component').then(m => m.ConnectionsComponent)
      },
      {
        path: 'lending',
        canMatch: [lendingFeatureGuard],
        loadChildren: () => import('./features/lending/lending.routes').then(m => m.LENDING_ROUTES)
      },
      {
        path: 'repo-desk',
        canMatch: [repoDeskFeatureGuard],
        canActivate: [roleGuard(['TRADER', 'REGISTRY_ADMIN'])],
        loadComponent: () => import('./features/repo-desk/repo-desk.component').then(m => m.RepoDeskComponent)
      },
      {
        path: 'issuances',
        canActivate: [roleGuard(['ISSUER', 'REGISTRY_ADMIN'])],
        loadChildren: () => import('./features/issuances/issuances.routes').then(m => m.ISSUANCE_ROUTES)
      },
      {
        path: 'investments',
        canActivate: [roleGuard(['INVESTOR', 'REGISTRY_ADMIN'])],
        loadChildren: () => import('./features/investments/investments.routes').then(m => m.INVESTMENT_ROUTES)
      },
      {
        path: 'trading',
        canActivate: [roleGuard(['TRADER', 'REGISTRY_ADMIN'])],
        loadComponent: () => import('./features/trading/trading-desk.component').then(m => m.TradingDeskComponent)
      },
      {
        path: 'marketplace',
        loadChildren: () => import('./features/marketplace/marketplace.routes').then(m => m.MARKETPLACE_ROUTES)
      },
      {
        path: 'publisher',
        canActivate: [roleGuard(['DAPP_PUBLISHER', 'COMPANY_ADMIN', 'REGISTRY_ADMIN'])],
        loadChildren: () => import('./features/publisher/publisher.routes').then(m => m.PUBLISHER_ROUTES)
      },
      {
        path: 'company-admin',
        canActivate: [roleGuard(['COMPANY_ADMIN', 'REGISTRY_ADMIN'])],
        loadChildren: () => import('./features/company-admin/company-admin.routes').then(m => m.COMPANY_ADMIN_ROUTES)
      },
      {
        path: 'kyc',
        loadComponent: () => import('./features/kyc/kyc-status.component').then(m => m.KycStatusComponent)
      },
      {
        path: 'endpoints',
        loadComponent: () => import('./features/endpoints/endpoints-list.component').then(m => m.EndpointsListComponent)
      },
      {
        path: 'security',
        loadComponent: () => import('./features/security/security.component').then(m => m.SecurityComponent)
      },
      {
        path: 'webhooks',
        canActivate: [roleGuard(['COMPANY_ADMIN'])],
        loadComponent: () => import('./features/webhooks/webhooks.component').then(m => m.WebhooksComponent)
      },
      {
        path: 'support',
        loadComponent: () => import('./features/support/support-list.component').then(m => m.SupportListComponent)
      },
      {
        path: 'support/:id',
        loadComponent: () => import('./features/support/support-detail.component').then(m => m.SupportDetailComponent)
      }
    ]
  },
  {
    path: 'change-password',
    canActivate: [changePasswordGuard],
    loadComponent: () => import('./core/auth/change-password.component').then(m => m.ChangePasswordComponent)
  },
  {
    path: 'login',
    loadComponent: () => import('./core/auth/login.component').then(m => m.LoginComponent)
  },
  {
    path: 'select-company',
    canActivate: [authGuard],
    loadComponent: () => import('./features/admin-handoff/select-company.component').then(m => m.SelectCompanyComponent)
  },
  { path: '**', redirectTo: '' }
];
