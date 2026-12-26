# Changelog

All notable changes to Registerwerk are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/). There is no released version yet.

## [Unreleased]

The state of the project ahead of its first release. Registerwerk is a reference implementation;
[known limitations](docs/platform/known-limitations.md) lists what is not built or not verified.

### What the project contains

- **Register.** Legal entities, onboarding and KYC, issuance approval, primary-market subscriptions, register
  holders, secondary trading, corporate actions, register statements, regulatory-report prototypes and the
  hand-over to a successor registrar.
- **Control.** Step-up authentication, four-eyes approval with an in-app queue, a hash-chained and signed audit
  log, sanctions screening, legal blocks (Sperrvermerk), Travel Rule messaging and a production-mode switch that
  turns readiness checks into start-up refusals.
- **Chains.** Ethereum and EVM chains, Solana, Starknet, Stellar and Canton; on-chain organisation identity,
  permissions, a dApp marketplace, repo and securities-backed lending (release-gated).
- **Portals and docs.** Operator and customer portals, and documentation in English with German, French, Spanish
  and Italian translations of part of the pages.

### Added

- Partial redemption of bonds: the registry proposes repaying part of the nominal on a coupon date, a second registry
  administrator approves, and on settlement the nominal of a unit drops while the units stay. Later coupons, the redemption at
  maturity and the register statement use what is still owed. Recreate a demo database: `asset_bond_terms` has a new
  column.
- Secondary trades of ERC-20 and ERC-3643 assets settle delivery versus payment on chain when paid in stablecoin:
  the buyer pays into the settlement contract, the seller delivers and is paid in one transaction, and the register
  follows what the chain shows. A deployed asset can now be sold with the default settings. Recreate a demo database:
  `trade_execution` has a new column and `trade_dvp` is new.
- The browser suite opens every screen of both portals for each role that may see it, and a new workflow runs both
  suites against the built containers, nightly and on pull requests. The demo has a relationship manager
  (`relationship.manager@registerwerk-demo.internal`).
- A company administrator can delete a KYC document their own company uploaded, until a KYC decision or a
  beneficial-owner record has relied on it. Recreate a demo database: `kyc_document` has two new columns.
- Held payouts on an asset's corporate actions: once a blocked holder passes the eligibility checks again, the
  operator records the payment of the entitlement that settlement had held back (second approver). After a redemption
  has run, that also burns the units it paid for.
- Floating-rate coupons can be paid: the operator records each period's reference rate from its fixing date on (step-up
  and a second approver), which sets the amount. The fixing lag in TARGET days is part of the bond terms (default 2).
- MIT licence, with a GPL-3.0 exception for the ERC-3643-based contracts
  ([third-party notices](THIRD-PARTY-NOTICES.md)), a dependency-licence check, a security policy and a
  contribution guide.
- A recorded walkthrough of one issuance from draft to investor positions, with the script that records it.
- An RPC fallback indexer for EVM chains that have neither a Graph Node nor Chaincache (off by default, on in the
  demo). It reads finalized ERC-20 `Transfer` events and counts a token as indexed only once its history matches
  the total supply.
- Native Starknet and Stellar token operations from the register: whitelist or allowlist, mint, freeze, unfreeze
  and forced transfer on the Cairo ERC-20 and the Soroban token. Subscription settlement mints on both, and a
  Sperrvermerk freeze now reaches them (Starknet confirms only at L1 finality).
- Issuers can allocate, confirm payment and settle subscription orders in the customer portal (settling needs a
  second approver); the operator portal has a holder whitelist panel.
- Post-quantum protection where Registerwerk chooses the algorithm: hybrid Ed25519 + ML-DSA-65 audit signatures
  over a SHA-384 hash chain, AES-256-GCM keystores and HS512 session tokens.
- ERC-7984 confidential tokens on OpenZeppelin Confidential Contracts and the current Zama SDK, a Soroban RWA
  token for Stellar, a CIP-0056 token registry for Canton, and an AWS KMS audit-signing provider.
- Connections between issuers and investors (issue #3): an issuer looks an investor up by entity number or e-mail
  and asks to connect; the investor accepts or declines, either side can end it, and the issuer can pick a connected
  investor when requesting a holder entry. New module `connection` with `ConnectionGate`.
- The Holder Blocks page shows how far each block's freeze has arrived on chain ("2 of 3 confirmed") and the state
  on every deployment.

### Changed

- A paid order on an ERC-3643 token whose investor is not yet in the identity registry offers "Register investor"
  in the operator portal, and settlement refuses it with that reason instead of failing on chain.
- Redemption now burns ERC-3643 units through the token's T-REX suite, and the asset becomes `REDEEMED` only
  once those burns are final, as for ERC-20, ERC-721 and ERC-1155. Before, the operator had to burn each holder by
  hand.
- The Helm chart's bundled database is one PostgreSQL 18 instance from the official image (development and tests
  only) instead of the Bitnami subchart; data is not carried over. The production overlay uses CloudNativePG.
- The database migrations are one baseline again (`V1__initial_schema.sql`). A database created by an earlier
  development build cannot be upgraded: recreate it (`docker compose down -v`).
- Ethereum components target the Glamsterdam upgrade; deployment is enabled by default on Sepolia only.
- ERC-3525 and ERC-7540 follow their specifications. The paymaster uses EntryPoint v0.9.
- Solana Token-2022, Starknet (Cairo 2.22, RPC 0.10) and Canton 3.7 integrations were rewritten or upgraded.
- Settling a subscription now needs a second approver. On an ERC-20 it admits the subscriber's wallet to the
  token's whitelist and mints in one transaction (the new `mintAndWhitelist`).
- The issue size is a money amount. One unit's nominal is the bond face value, else the asset's denomination;
  allocation is capped by units x nominal and the amount due is derived from it. Existing assets without a
  denomination fail closed (409) at allocation and payment confirmation until one is set.
- Both portals show units and nominal value separately. The demo issuer is enrolled for step-up (TOTP).
- Contract addresses are found under `<chain>-<network>` as well as the chain identifier, so testnet chains resolve.
- The demo records the creation block of its pre-seeded tokens, so the RPC indexer covers them.
- The vault wizard deploys to testnet by default and shows the network.
- The demo uses clearly fictional companies on reserved `.example` domains.
- E-mails for things that wait on somebody: approvers hear of a new approval request, an issuer of a new
  subscription order, and a company of a support session opened in its name (without the session's reason).
- Register statements have screens: the operator lists them with their delivery state and can issue one on request,
  investors see those issued to them, and a public page checks a printed statement. In the demo, one holding of the
  equity token is an individual entry.
- Investors choose from a list of offerings and their own wallets instead of typing an asset ID and an address.
  They see the offerings of issuers they are connected with; the demo connects each issuer with the investors
  already holding its assets. The order endpoint itself is unchanged.
- The test template starts without the unpublished Chaincache component.
- Dependencies and images were brought up to date, among them Spring Boot 4.2 with Modulith 2.2, Angular 22.3,
  Forge 1.11, PostgreSQL 18.7, Kong 3.9.5, Node 26.15 and Tempo 3.1. Tempo 3 cannot be rolled back to 2.x.

### Removed

- The route `POST /assets/{assetId}/holders/{holderId}/whitelist`, which granted on-chain transfer rights without
  step-up, a second approver or screening.
- Fhenix and Inco support, unused contracts, deprecated token standards and the earlier crypto formats. Earlier
  keystores, development-KEK data keys and unencrypted authenticator secrets are refused at start-up.

### Fixed

- The register statement printed the nominal of one unit as "issuance volume".
- Screens no longer ask for data the signed-in role is refused: My Positions for users without the Investor role,
  the KYC documents for users other than the company administrator, the operator's customer and asset pages for
  auditors, and the indexer list for compliance officers and auditors, which now names each chain itself.
- A node with pruned history answered the chain identity check with its oldest block, which was saved as the chain's
  genesis; nodes that keep more history were then quarantined. The check now reads block 0 and saves nothing when a
  node cannot serve it. If a public chain has such a saved value, reset the genesis pin once.
- The customer's KYC upload offered file types that the server refuses.
- The live holder view reads a token's history from its creation block, so a pruned node can no longer answer with
  only part of it.
- An audit record with a decimal in its payload never verified again: it was hashed as `1500.000000000000000000` and
  stored as `1500.0`, so the chain check reported tampering and `/actuator/health` went `DOWN` (the demo did within
  minutes, through the confidential balance reconciliation). Large amounts were also stored rounded. Decimals are now
  stored as strings. Records written before this stay unverifiable; recreate a demo database.
- ERC-4626 and ERC-7540 vaults could not be deployed: nothing recorded the asset a vault takes deposits in. The
  deployment request now carries it (`underlyingAssetId`), and the vault wizard sends it instead of dropping it.
- The vault and bond deployment wizards had no entry point, offered a token standard the backend does not read and
  asked for values that were discarded. They now use the asset's standard and are opened from the Deployments tab.
- The operator's Transactions tab of an ERC-3643 asset said "No transactions yet" until Refresh was pressed, and a
  removed trusted issuer, mint rule or term sheet stayed on screen.
- The operator's asset edit screen could not save an asset without a currency, and offered six fields that were
  ignored (token standard, on-chain level, status, total supply, decimals, issuer).
- Screens read fields the API does not send: the audit log showed no event payload, the asset overview showed a total
  supply of 0 for every asset, and the jurisdiction of a KYC document was never returned.
- The customer portal offered to delete KYC documents, which only an administrator may do.
- The operator portal sent no second-factor proof with keystore export, granting a confidential viewer, issuing
  KYC and AML claims and registering an organization, so every attempt was refused. After a KYC approval the
  claims are now asked for one at a time, each with its own approval.
- The operator's list of subscription orders named investors by ID instead of company name.
- Events published outside a transaction never reached their after-commit listeners, silently: the scheduled
  confidential-balance reconciliation raised no mismatch alert, dead-lettered audit records opened no DORA
  incident, a Canton bond redemption was not applied to the register, and Solana forced moves raised no lending
  warning. A restart delivered them later.
- Registering an organization or deploying an ONCHAINID on a chain without a configured factory answered 500
  "An unexpected error occurred" instead of naming the missing setting.
- With `ENTRA_ENABLED=true` nobody could sign in to the operator portal, which has no Entra sign-in, and step-up
  asked for Entra even for Registerwerk's own tokens. Operator accounts (built-in, no legal entity) now keep the
  password login and local TOTP step-up. The login answers every other account with 401, no longer with 404.
- A refused request on an idempotent endpoint could answer with malformed JSON when the `Idempotency-Key`
  contained a backslash.
- The documented `pg_dump` restore failed on an existing schema (`--clean` cannot drop the partitioned tables’
  inherited constraints). It now restores into an empty database.
- RPC nodes without `eth_syncing` (Avalanche, Arbitrum) are no longer marked unhealthy.
- Factory deployments failed with "event not found in receipt" (ERC-20 and the other factory standards, vaults,
  the confidential factory and the ERC-3643 suite), and so did confirming them: the backend searched for event
  topics with a doubled `0x` prefix.
- A first-time investor could not receive ERC-20 units: the token refused the mint to a wallet that was not
  whitelisted, and no flow could whitelist it before settlement.
- Users were signed out at random while pages loaded: the CSRF token was replaced on every request, so a write
  sent alongside reads could be refused. It is now replaced only when a session starts or ends.
- The customer portal could not submit a new issuance: reading a public endpoint deleted the CSRF cookie.
- The customer portal's live token-holder view showed no balances, 0 % shares and every wallet as whitelisted.
- Solana registry controls that read a token account (freeze, thaw, forced transfer, burn, mint to holder) threw
  an error.
- The demo could not deploy a new token from the portals, and a token minted there never reached the register:
  nothing indexed the demo chain.
- `docker compose up --build` failed with Compose 5 because the image builds asked for host networking.
- Reverted Starknet transactions could be recorded as confirmed.
- Confidential Travel Rule screening never ran.
- Solana forced transfers did not check the owner of the destination account.
- The bond wizard deployed every standard to Ethereum, and the vault wizard targeted mainnet without saying so.
- The AWS, Google and Azure key-service libraries were missing from the packaged backend.
- ONCHAINID creation called a function the pinned `IdFactory` does not have. It now uses
  `createIdentityWithManagementKeys` with a per-entity anchor wallet; the registry signer must own the factory.
- The demo's Green Bond never counted as indexed: its seeded placeholder history was added to the real token's
  mints, so the supply check failed.
- The ERC-3525 whitelist routes granted transfer rights without step-up, a second approver or destination checks.
- Portal tables that load their rows asynchronously showed every row at once, their pager read "0 of 0" and
  clicking a column header did nothing.
- A request to have a wallet entered in an ERC-3643 identity registry reached nobody: it was only written to the
  audit log, under the company's id as the acting user. Requests are now stored and validated, shown to the
  operator under **Compliance, Wallet Registrations** (register or reject with a reason, with an e-mail to the
  registry administrators), and the company sees the state on the investment page.
- Registering and removing an identity-registry wallet in the operator portal always failed with 403, because the
  portal sent no step-up or second-approver token.
- The investment page asked for the whole identity registry, which investors may not read, so their identity
  status never loaded. It now asks for the company's own wallets and requests only.
- The company API did not return the registration country, so the customer page showed none and the
  identity-registry dialog never prefilled it.

### Security

- nginx 1.30.7 in the portal and documentation images, Guava 33.7.2 in the backend, and patched npm packages in
  the relayer and the subgraph build tools.
- ERC-3643: the claim check asks the trusted issuer instead of an issuer named by the investor's identity
  contract ([upstream issue 101](https://github.com/ERC-3643/ERC-3643/issues/101)).
