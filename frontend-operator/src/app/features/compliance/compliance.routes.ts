import { Routes } from '@angular/router';
import { roleGuard } from '../../core/auth/auth.guard';

/**
 * KYC queue and review (T8-03): registry administrators and compliance officers. Kept in a constant so the
 * route table and its spec cannot drift apart; the backend (`KycReviewController`) is the actual boundary.
 */
export const KYC_REVIEW_ROLES = ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] as const;

export const COMPLIANCE_ROUTES: Routes = [
  {
    path: 'kyc',
    canActivate: [roleGuard],
    data: { roles: KYC_REVIEW_ROLES },
    loadComponent: () =>
      import('./kyc/kyc-queue.component').then(
        (m) => m.KycQueueComponent,
      ),
  },
  {
    path: 'kyc/:id',
    canActivate: [roleGuard],
    data: { roles: KYC_REVIEW_ROLES },
    loadComponent: () =>
      import('./kyc/kyc-review.component').then(
        (m) => m.KycReviewComponent,
      ),
  },
  {
    path: 'screening',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./screening/screening-queue.component').then(
        (m) => m.ScreeningQueueComponent,
      ),
  },
  {
    path: 'screening/runs/:runId',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./screening/screening-run-detail.component').then(
        (m) => m.ScreeningRunDetailComponent,
      ),
  },
  {
    path: 'chain-drift',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./chain-drift/chain-drift-queue.component').then(
        (m) => m.ChainDriftQueueComponent,
      ),
  },
  {
    path: 'casp-register',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./casp-register/casp-register.component').then(
        (m) => m.CaspRegisterComponent,
      ),
  },
  {
    path: 'travel-rule-peers',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./travel-rule-peers/travel-rule-peers.component').then(
        (m) => m.TravelRulePeersComponent,
      ),
  },
  {
    path: 'identity-requests',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./identity-requests/identity-requests.component').then(
        (m) => m.IdentityRequestsComponent,
      ),
  },
  {
    path: 'entity-tasks',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./entity-tasks/entity-tasks.component').then(
        (m) => m.EntityTasksComponent,
      ),
  },
  {
    path: 'register-statements',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./register-statements/register-statements.component').then(
        (m) => m.RegisterStatementsComponent,
      ),
  },
  {
    path: 'holder-blocks',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./holder-blocks/holder-blocks.component').then(
        (m) => m.HolderBlocksComponent,
      ),
  },
  {
    path: 'dora',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN'] },
    loadComponent: () =>
      import('./dora/dora-dashboard.component').then(
        (m) => m.DoraDashboardComponent,
      ),
  },
  {
    path: 'access-reviews',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./access-reviews/access-review-list.component').then(
        (m) => m.AccessReviewListComponent,
      ),
  },
  {
    path: 'access-reviews/:id',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./access-reviews/access-review-detail.component').then(
        (m) => m.AccessReviewDetailComponent,
      ),
  },
  {
    path: 'reporting',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./regulatory-reporting/regulatory-reporting.component').then(
        (m) => m.RegulatoryReportingComponent,
      ),
  },
  {
    path: 'dsar',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN'] },
    loadComponent: () =>
      import('./dsar/erasure-queue.component').then(
        (m) => m.ErasureQueueComponent,
      ),
  },
  {
    path: 'support-tickets',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./support-tickets/support-ticket-queue.component').then(
        (m) => m.SupportTicketQueueComponent,
      ),
  },
  {
    path: 'support-tickets/:id',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./support-tickets/support-ticket-detail.component').then(
        (m) => m.SupportTicketDetailComponent,
      ),
  },
  {
    path: 'token-admin-grants',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER'] },
    loadComponent: () =>
      import('./token-admin-grants/token-admin-grant-list.component').then(
        (m) => m.TokenAdminGrantListComponent,
      ),
  },
  {
    path: 'unresolved-compensation',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./finality/unresolved-compensation-queue.component').then(
        (m) => m.UnresolvedCompensationQueueComponent,
      ),
  },
  {
    path: 'finality-policy',
    canActivate: [roleGuard],
    data: { roles: ['REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT'] },
    loadComponent: () =>
      import('./finality/finality-policy.component').then(
        (m) => m.FinalityPolicyComponent,
      ),
  },
  { path: '', redirectTo: 'screening', pathMatch: 'full' },
];
