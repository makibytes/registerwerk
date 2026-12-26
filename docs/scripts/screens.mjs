// Every screen of both portals, for the `all-screens` journey in verify-frontends.mjs. scripts/check-screen-coverage.mjs
// compares this list with the portals' route files, so a new route needs an entry here.
//
//   route  the path as the route files declare it
//   as     the accounts that open it (every seeded role that the route lets in)
//   shows  text that proves the screen rendered, not merely the shell around it
//   record for a path with a parameter: which record to open it with (see screenRecords in verify-frontends.mjs)
//   status HTTP statuses the screen is expected to receive (an invalid link, for example)
//   skip   why nobody opens it here

// Operator accounts: REGISTRY_ADMIN, COMPLIANCE_OFFICER, AUDIT and RELATIONSHIP_MANAGER.
const staff = ['admin', 'compliance', 'audit'];
const officers = ['admin', 'compliance'];
const readers = ['admin', 'audit'];

// Customer accounts: a company's administrator who also issues, a trader, an investor who also trades, a company
// administrator only, and a dApp publisher.
const everyCustomer = ['issuer', 'trader', 'investor', 'companyAdmin', 'publisher'];
const companyAdmins = ['issuer', 'companyAdmin'];

const operator = [
  { route: '/login', skip: 'every journey signs in through it' },
  { route: '/change-password', skip: 'only reachable while a password change is due' },
  { route: '/dashboard', as: [...staff, 'relationship'], shows: 'Registry overview' },
  { route: '/my-clients', as: ['relationship'], shows: 'My Clients' },
  { route: '/customers', as: readers, shows: 'Customers' },
  { route: '/customers/:id', as: readers, record: 'entity', shows: 'Customer details' },
  { route: '/users', as: ['admin'], shows: 'Users' },
  { route: '/registry', as: readers, shows: 'Entities and capital relationships' },
  { route: '/onboarding/create', as: ['admin'], shows: 'Register new legal entity' },
  { route: '/onboarding/token/:entityId', as: ['admin'], record: 'entity', shows: 'Onboarding token' },
  { route: '/assets', as: readers, shows: 'Assets' },
  { route: '/assets/:id', as: readers, record: 'asset', shows: 'Asset details' },
  { route: '/assets/:id/edit', as: ['admin'], record: 'asset', shows: 'Edit asset' },
  { route: '/assets/:id/wizards/bond-issuance', as: ['admin'], record: 'bondAsset', shows: 'New Bond Instrument' },
  { route: '/assets/:id/wizards/vault-setup', as: ['admin'], record: 'vaultAsset', shows: 'New Vault' },
  { route: '/audit', as: readers, shows: 'Audit Log' },
  { route: '/compliance/kyc', as: officers, shows: 'KYC Queue' },
  { route: '/compliance/kyc/:id', as: officers, record: 'entity', shows: 'KYC' },
  { route: '/compliance/screening', as: officers, shows: 'Sanctions & PEP Screening Queue' },
  { route: '/compliance/screening/runs/:runId', as: officers, record: 'screeningRun', shows: 'Screening run details' },
  { route: '/compliance/chain-drift', as: staff, shows: 'Chain Drift' },
  { route: '/compliance/casp-register', as: officers, shows: 'CASP Authorization Register' },
  { route: '/compliance/travel-rule-peers', as: officers, shows: 'Travel Rule peers' },
  { route: '/compliance/identity-requests', as: staff, shows: 'Wallet Registrations' },
  { route: '/compliance/entity-tasks', as: staff, shows: 'Entity Tasks' },
  { route: '/compliance/register-statements', as: staff, shows: 'Register Statements' },
  { route: '/compliance/holder-blocks', as: officers, shows: 'Holder Blocks' },
  { route: '/compliance/dora', as: ['admin'], shows: 'DORA ICT Resilience' },
  { route: '/compliance/access-reviews', as: officers, shows: 'Access Reviews' },
  { route: '/compliance/access-reviews/:id', as: officers, record: 'accessReview', shows: 'snapshotted roles' },
  { route: '/compliance/reporting', as: officers, shows: 'Regulatory Reporting' },
  { route: '/compliance/dsar', as: ['admin'], shows: 'Erasure Requests' },
  { route: '/compliance/support-tickets', as: staff, shows: 'Support Tickets' },
  { route: '/compliance/support-tickets/:id', as: staff, record: 'supportTicket', shows: 'Support ticket details' },
  { route: '/compliance/token-admin-grants', as: officers, shows: 'Token Admin Grants' },
  { route: '/compliance/unresolved-compensation', as: staff, shows: 'Unresolved Compensation' },
  { route: '/compliance/finality-policy', as: staff, shows: 'Finality Policy' },
  { route: '/approvals', as: officers, shows: 'Approvals' },
  { route: '/organizations', as: ['admin'], shows: 'Organizations' },
  { route: '/organizations/:id', as: ['admin'], record: 'organization', shows: 'Wallet' },
  { route: '/permissions', as: ['admin'], shows: 'Permission Framework' },
  { route: '/permissions/:id', as: ['admin'], record: 'permission', shows: 'Grant' },
  { route: '/trading', as: ['admin'], shows: 'Trading: Unresolved Payments' },
  { route: '/repo-disputes', as: ['admin'], shows: 'Repo Desk: Disputes' },
  { route: '/lending', as: ['admin'], shows: 'Lending Markets' },
  { route: '/payment-rails', as: ['admin'], shows: 'Payment Rails' },
  { route: '/dapp-review', as: ['admin'], shows: 'dApp Review Queue' },
  { route: '/dapp-review/:versionId', as: ['admin'], record: 'dappVersion', shows: 'Manifest' },
  { route: '/dapp-catalog', as: ['admin'], shows: 'dApp Catalog' },
  { route: '/transactions', as: readers, shows: 'Transactions' },
  { route: '/transactions/outbox', as: ['admin'], shows: 'Stuck outbox' },
  { route: '/network-nodes', as: ['admin'], shows: 'Network Nodes' },
  { route: '/chain-crypto', as: staff, shows: 'Chain crypto' },
  { route: '/connections', as: ['admin'], shows: 'Connections' },
  { route: '/key-migrations', as: staff, shows: 'Key migration' },
  { route: '/wallets', as: ['admin'], shows: 'Wallets' },
  { route: '/wallets/:id', as: ['admin'], record: 'wallet', shows: 'Wallet' },
  { route: '/endpoints', as: ['admin'], shows: 'Endpoints' },
  { route: '/indexers', as: staff, shows: 'Indexers' },
];

const customer = [
  { route: '/login', skip: 'every journey signs in through it' },
  { route: '/change-password', skip: 'only reachable while a password change is due' },
  { route: '/select-company', as: ['operator'], shows: 'Select a Company' },
  { route: '/admin/handoff', as: ['visitor'], shows: 'Impersonation could not be started' },
  { route: '/verify-statement', as: ['visitor'], shows: 'Check a register statement' },
  { route: '/register/:token', as: ['visitor'], record: 'badToken', shows: 'registration', status: [400, 404] },
  { route: '/reset-password/:token', as: ['visitor'], record: 'badToken', shows: 'password', status: [400, 404] },
  { route: '/onboarding', as: ['visitor'], shows: 'Account Setup' },
  { route: '/onboarding/redeem/:token', as: ['visitor'], record: 'badToken', shows: 'Account Setup', status: [400, 404] },
  { route: '/onboarding/setup-users', as: ['companyAdmin'], shows: 'Set Up Users' },
  { route: '/onboarding/setup-idp', as: ['companyAdmin'], shows: 'Identity Provider Settings' },
  { route: '/dashboard', as: everyCustomer, shows: 'Dashboard' },
  { route: '/positions', as: everyCustomer, shows: 'Every holding across' },
  { route: '/key-migration', as: ['issuer', 'investor', 'companyAdmin'], shows: 'key of a wallet' },
  { route: '/statements', as: ['issuer', 'investor', 'companyAdmin'], shows: 'Register Statements' },
  { route: '/connections', as: ['issuer', 'investor', 'companyAdmin'], shows: 'agreed to deal with each other' },
  { route: '/lending', as: ['trader', 'investor'], shows: 'Borrow against your holdings' },
  { route: '/lending/borrow/:holderId', as: ['investor'], record: 'holding', shows: 'Borrow against this position' },
  { route: '/lending/loans', as: ['trader', 'investor'], shows: 'Repay any time' },
  { route: '/lending/supply', as: ['trader', 'investor'], shows: 'Supply & Earn' },
  { route: '/repo-desk', as: ['trader', 'investor'], shows: 'Repo Desk' },
  { route: '/issuances', as: ['issuer'], shows: 'My Issuances' },
  { route: '/issuances/new', as: ['issuer'], shows: 'New Issuance' },
  { route: '/issuances/:id', as: ['issuer'], record: 'issuance', shows: 'Lifecycle' },
  { route: '/investments', as: ['investor'], shows: 'My Investments' },
  { route: '/investments/orders', as: ['investor'], shows: 'My Orders' },
  { route: '/investments/:holderId', as: ['investor'], record: 'holding', shows: 'Units held' },
  { route: '/trading', as: ['trader', 'investor'], shows: 'Trading' },
  { route: '/marketplace', as: everyCustomer, shows: 'dApp Marketplace' },
  { route: '/marketplace/:slug', as: everyCustomer, record: 'dapp', shows: 'Permissions & Claims' },
  { route: '/publisher', as: ['companyAdmin', 'publisher'], shows: 'My dApps' },
  { route: '/publisher/:listingId/publish', as: ['publisher'], record: 'listing', shows: 'Publish' },
  { route: '/company-admin/users', as: companyAdmins, shows: 'Company Admin' },
  { route: '/company-admin/idp', as: companyAdmins, shows: 'Company Admin' },
  { route: '/company-admin/external-ids', as: companyAdmins, shows: 'External IDs' },
  { route: '/company-admin/org-identity', as: companyAdmins, shows: 'Company Admin' },
  { route: '/company-admin/beneficial-owners', as: companyAdmins, shows: 'Company Admin' },
  { route: '/kyc', as: everyCustomer, shows: 'KYC & Compliance Documents' },
  { route: '/endpoints', as: everyCustomer, shows: 'Endpoints' },
  { route: '/security', as: everyCustomer, shows: 'Security' },
  { route: '/webhooks', as: companyAdmins, shows: 'Webhooks' },
  { route: '/support', as: everyCustomer, shows: 'technical, compliance, billing' },
  { route: '/support/:id', as: ['companyAdmin'], record: 'myTicket', shows: 'Browser suite question' },
];

export const screens = { operator, customer };
