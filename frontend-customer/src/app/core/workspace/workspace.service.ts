import { Injectable, inject, signal } from '@angular/core';
import { AuthService } from '../auth/auth.service';
import { PlatformCapabilitiesService } from '../feature/platform-capabilities';

export type WorkspaceKey = 'INVESTOR' | 'TRADER' | 'ISSUER';

export interface WorkspaceNavLink {
  label: string;
  route: string;
  icon: string;
  roles?: readonly string[];
  feature?: 'lending' | 'repoDesk';
}

export interface WorkspaceDef {
  key: WorkspaceKey;
  label: string;
  icon: string;
  links: WorkspaceNavLink[];
}

const STORAGE_KEY = 'rw.workspace';

/** Priority order used when no workspace is stored yet and more than one is eligible. */
const DEFAULT_PRIORITY: WorkspaceKey[] = ['TRADER', 'INVESTOR', 'ISSUER'];

const WORKSPACES: Record<WorkspaceKey, WorkspaceDef> = {
  TRADER: {
    key: 'TRADER',
    label: 'Trader',
    icon: 'candlestick_chart',
    links: [
      { label: 'Dashboard', route: '/dashboard', icon: 'grid_view' },
      { label: 'Securities-backed Lending', route: '/lending', icon: 'water_drop', feature: 'lending' },
      { label: 'Repo Desk', route: '/repo-desk', icon: 'swap_horiz', roles: ['TRADER', 'REGISTRY_ADMIN'], feature: 'repoDesk' },
      { label: 'Trading Desk', route: '/trading', icon: 'candlestick_chart', roles: ['TRADER', 'REGISTRY_ADMIN'] },
      { label: 'My Positions', route: '/positions', icon: 'account_balance_wallet' },
      { label: 'Marketplace', route: '/marketplace', icon: 'storefront' },
    ],
  },
  INVESTOR: {
    key: 'INVESTOR',
    label: 'Investor',
    icon: 'savings',
    links: [
      { label: 'Dashboard', route: '/dashboard', icon: 'grid_view' },
      { label: 'My Positions', route: '/positions', icon: 'account_balance_wallet' },
      { label: 'Investments', route: '/investments', icon: 'savings', roles: ['INVESTOR', 'REGISTRY_ADMIN'] },
      { label: 'My Orders', route: '/investments/orders', icon: 'receipt_long', roles: ['INVESTOR', 'REGISTRY_ADMIN'] },
      { label: 'Statements', route: '/statements', icon: 'description', roles: ['INVESTOR', 'REGISTRY_ADMIN'] },
      { label: 'Connections', route: '/connections', icon: 'handshake', roles: ['INVESTOR', 'REGISTRY_ADMIN'] },
      { label: 'Marketplace', route: '/marketplace', icon: 'storefront' },
    ],
  },
  ISSUER: {
    key: 'ISSUER',
    label: 'Issuer',
    icon: 'description',
    links: [
      { label: 'Dashboard', route: '/dashboard', icon: 'grid_view' },
      { label: 'Issuances', route: '/issuances', icon: 'description', roles: ['ISSUER', 'REGISTRY_ADMIN'] },
      // A company admin of an investor lands in this workspace too: the page shows the side of their company.
      { label: 'Connections', route: '/connections', icon: 'handshake', roles: ['ISSUER', 'COMPANY_ADMIN', 'REGISTRY_ADMIN'] },
      { label: 'My dApps', route: '/publisher', icon: 'widgets', roles: ['DAPP_PUBLISHER', 'COMPANY_ADMIN', 'REGISTRY_ADMIN'] },
      { label: 'Company Admin', route: '/company-admin', icon: 'manage_accounts', roles: ['COMPANY_ADMIN', 'REGISTRY_ADMIN'] },
      { label: 'Marketplace', route: '/marketplace', icon: 'storefront' },
    ],
  },
};

/** Which roles make a given workspace eligible; REGISTRY_ADMIN (impersonation) sees all three. */
const ELIGIBILITY: Record<WorkspaceKey, string[]> = {
  TRADER: ['TRADER', 'REGISTRY_ADMIN'],
  INVESTOR: ['INVESTOR', 'REGISTRY_ADMIN'],
  ISSUER: ['ISSUER', 'COMPANY_ADMIN', 'DAPP_PUBLISHER', 'REGISTRY_ADMIN'],
};

/**
 * Drives the top-bar workspace switcher (Investor / Trader / Issuer) that replaced the flat,
 * role-filtered link list in `layout/nav/nav.component.ts` — each workspace surfaces only the
 * tools relevant to that job, instead of every feature the account happens to hold a role for
 * appearing in one undifferentiated bar. `Trading` and `Issuances` etc. still exist as the same
 * routes/components as before; this only changes how they're grouped and discovered.
 */
@Injectable({ providedIn: 'root' })
export class WorkspaceService {
  private readonly auth = inject(AuthService);
  private readonly capabilities = inject(PlatformCapabilitiesService);

  private readonly _current = signal<WorkspaceKey | null>(null);
  readonly current = this._current.asReadonly();

  /** Workspaces the logged-in user's roles make eligible, in the fixed display order. */
  eligibleWorkspaces(): WorkspaceDef[] {
    return DEFAULT_PRIORITY
      .filter((key) => ELIGIBILITY[key].some((role) => this.auth.hasRole(role)))
      .map((key) => this.withAccessibleLinks(WORKSPACES[key]));
  }

  /** The active workspace definition, initializing from storage or the eligible default. */
  activeWorkspace(): WorkspaceDef {
    const key = this.resolveActiveKey();
    return this.withAccessibleLinks(WORKSPACES[key]);
  }

  setWorkspace(key: WorkspaceKey): void {
    if (!this.isEligible(key)) return;
    this._current.set(key);
    try {
      window.localStorage.setItem(STORAGE_KEY, key);
    } catch {
      // Storage can be unavailable (private browsing, quota) — the in-memory signal still works
      // for the rest of this session, it just won't be remembered on next login.
    }
  }

  private resolveActiveKey(): WorkspaceKey {
    const inMemory = this._current();
    if (inMemory && this.isEligible(inMemory)) return inMemory;

    const stored = this.readStored();
    if (stored && this.isEligible(stored)) {
      this._current.set(stored);
      return stored;
    }

    const eligible = this.eligibleWorkspaces();
    const fallback = eligible[0]?.key ?? 'INVESTOR';
    this._current.set(fallback);
    return fallback;
  }

  private isEligible(key: WorkspaceKey): boolean {
    return ELIGIBILITY[key].some((role) => this.auth.hasRole(role));
  }

  private withAccessibleLinks(workspace: WorkspaceDef): WorkspaceDef {
    return {
      ...workspace,
      links: workspace.links.filter(link =>
        this.featureEnabled(link)
          && (!link.roles || link.roles.some(role => this.auth.hasRole(role)))
      ),
    };
  }

  private featureEnabled(link: WorkspaceNavLink): boolean {
    if (link.feature === 'lending') return this.capabilities.lendingEnabled();
    if (link.feature === 'repoDesk') return this.capabilities.repoDeskEnabled();
    return true;
  }

  private readStored(): WorkspaceKey | null {
    try {
      const value = window.localStorage.getItem(STORAGE_KEY);
      return value === 'INVESTOR' || value === 'TRADER' || value === 'ISSUER' ? value : null;
    } catch {
      return null;
    }
  }
}
