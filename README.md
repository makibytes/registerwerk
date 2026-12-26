# Registerwerk

**An open-source reference implementation of an electronic-securities register: tokenised securities that are
issued, held, traded, financed and redeemed across several blockchains.**

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Backend CI](https://github.com/makibytes/registerwerk/actions/workflows/backend.yml/badge.svg)](https://github.com/makibytes/registerwerk/actions/workflows/backend.yml)
[![Frontend CI](https://github.com/makibytes/registerwerk/actions/workflows/frontend.yml/badge.svg)](https://github.com/makibytes/registerwerk/actions/workflows/frontend.yml)
[![Contracts CI](https://github.com/makibytes/registerwerk/actions/workflows/contracts.yml/badge.svg)](https://github.com/makibytes/registerwerk/actions/workflows/contracts.yml)
[![Documentation](https://github.com/makibytes/registerwerk/actions/workflows/docs.yml/badge.svg)](https://github.com/makibytes/registerwerk/actions/workflows/docs.yml)

![One issuance from the issuer's draft to the investors' positions, in the customer and operator portals](docs/assets/walkthrough/issuance.gif)

*One bond, end to end, on the demo stack: the issuer drafts and deploys it, the registrar approves, allocates
and settles with a second approver, and two investors receive their units.
[Step by step, with the video](docs/intro/walkthrough.md). All companies and people are fictitious, and no money
moves.*

> [!IMPORTANT]
> This repository is **not** evidence of eWpG compliance, regulatory authorisation, certification or production
> readiness. Those depend on a review specific to your organisation, instruments, jurisdiction and deployment.
> Read [what is not built or not verified](docs/platform/known-limitations.md) before relying on anything.

## What it does

- **The register's life cycle.** Customer onboarding and KYC, issuance approval, primary-market subscriptions,
  register holders, secondary trading, corporate actions, register statements and the hand-over to a successor
  registrar.
- **Two portals.** The operator portal for registry staff; the customer portal for issuers, investors, traders
  and company administrators. One deployment serves many customer legal entities.
- **Controls on sharp operations.** Step-up authentication, four-eyes approval with an in-app queue, legal blocks
  (Sperrvermerk), sanctions screening, Travel Rule messaging, and a production-mode switch that turns readiness
  checks into start-up refusals.
- **Evidence.** A hash-chained audit log with hybrid Ed25519 + ML-DSA-65 signatures
  ([what is post-quantum and what is not](docs/platform/post-quantum.md)).
- **Beyond issuance.** On-chain organisation identity and permissions, a dApp marketplace, a repo desk and
  securities-backed lending (both release-gated).
- **Documentation** in English, with German, French, Spanish and Italian translations of part of the pages.

### Chains and token standards

| Chain | Token standards |
|---|---|
| Ethereum, Polygon, Base, Arbitrum, Avalanche, Optimism | ERC-20, ERC-721, ERC-1155, ERC-3643 (T-REX), ERC-3525, ERC-4626, ERC-7540. Base: ERC-20 only in the customer portal's wizard |
| Ethereum and Polygon, confidential | ERC-7984 and confidential ERC-3643 (Zama fhEVM) |
| Solana | SPL, Token-2022, Token-2022 bond, Token-2022 confidential (deploys, issues no units) |
| Starknet | Cairo ERC-20 and ERC-3525 |
| Stellar | Soroban RWA token |
| Canton | CIP-0056 token and Daml bonds (fixed, floating, zero coupon) |

EVM contracts target the Glamsterdam upgrade, so deployment to an EVM chain is enabled only once an operator
confirms that the chain runs those rules; [by default that is Sepolia only](docs/platform/glamsterdam.md). The
integrations are tested against local chains; none has been run end to end on a public network.

## Screenshots

| | |
|---|---|
| ![Issuer drafting a bond](docs/assets/walkthrough/01-issuer-draft.png) | ![Registrar reviewing the issuance](docs/assets/walkthrough/02-registrar-review.png) |
| **Issuer** drafts a bond with its term sheet. | **Registrar** reviews and approves it. |
| ![Registrar allocating subscription orders](docs/assets/walkthrough/05-registrar-allocation.png) | ![Settlement waiting for a second approver](docs/assets/walkthrough/07-registrar-four-eyes.png) |
| **Registrar** allocates an oversubscribed issue. | Settlement needs **four eyes**: the request is filed and waits. |
| ![The second approver's inbox](docs/assets/walkthrough/08-approver-inbox.png) | ![Investor's position](docs/assets/walkthrough/09-investor-position.png) |
| A **second approver** sees the exact request and approves it with a one-time code. | **Investor** holds the position once the mint is final and indexed. |

## Quick start

You need Git and Docker with Compose. No Git submodule and no local toolchain is needed to run the stack. The
first build compiles everything, including the documentation in five languages, so expect it to take a while.

```bash
git clone https://github.com/makibytes/registerwerk.git && cd registerwerk
cp .env.example.test .env
docker compose up -d --build --wait
```

| Open | At |
|---|---|
| Operator portal | http://localhost:44200 |
| Customer portal | http://localhost:44201 |
| Documentation | http://localhost:48003 |
| Backend API and Swagger UI | http://localhost:48080/swagger-ui.html (enabled by the test template) |

### Demo sign-ins

| Portal | E-mail | Password | Who |
|---|---|---|---|
| Operator | `admin@local` | `changeme` (`DEFAULT_ADMIN_PASSWORD`) | built-in administrator, no authenticator yet |
| Operator | `dual-control.admin@registerwerk-demo.internal` | `demo1234!` | administrator with an authenticator, for step-up |
| Operator | `compliance.officer@registerwerk-demo.internal` | `demo1234!` | compliance officer with an authenticator, the second approver |
| Operator | `audit@registerwerk-demo.internal` | `demo1234!` | auditor, read-only |
| Operator | `relationship.manager@registerwerk-demo.internal` | `demo1234!` | relationship manager of Nirgendbank Invest, read-only |
| Customer | `heinz.weber@musterhafen-capital.example` | `demo1234!` | issuer (Musterhafen Capital) |
| Customer | `maria.braun@nirgendbank-invest.example` | `demo1234!` | investor and trader (Nirgendbank Invest) |
| Customer | `sandra.richter@fantasia-fonds.example` | `demo1234!` | investor and trader (Fantasia Digital Fonds) |

For step-up, add the demo secret `JBSWY3DPEHPK3PXP` to any authenticator app (TOTP); every seeded account with an
authenticator uses it. A code works once per account, so wait for the next one before a second action. The demo
runs a local Ethereum development chain (Anvil) under Sepolia's chain id, so nothing touches a public network.
That chain has no Graph Node, so the [RPC fallback indexer](docs/operator/indexers/evm-rpc.md) credits the
register from it.

> [!WARNING]
> These passwords, the secret and the development keys are **published**. The portals, the API gateway and the
> documentation server listen on all network interfaces, and the test template also exposes the backend API. Run
> the demo on a machine and network you trust, or set `FRONTEND_BIND_ADDR`, `KONG_BIND_ADDR`, `DOCS_BIND_ADDR`
> and `BACKEND_BIND_ADDR` to `127.0.0.1` in `.env`. For anything else, start from `.env.example` and read
> [production mode](docs/operator/security/production-mode.md).

Optional parts: `docker compose --profile confidential up -d` adds the relayer for confidential (Zama) tokens.
[Chaincache](docs/operator/blockchain/chaincache-integration.md) is a separate component that is not published;
the test template leaves it off. To stop the demo and delete its data: `docker compose down -v`.

## Architecture

Both portals are opened directly in the browser. The operator portal's nginx forwards `/api/` straight to the
backend, so registry staff are not locked out when the gateway is down. The customer portal's API calls pass
through Kong, which adds rate limiting, caching and security headers. The backend validates every token itself.

```mermaid
graph TB
    OP["Operator portal :44200<br/>Angular 22"] -->|/api| BE
    CU["Customer portal :44201<br/>Angular 22"] -->|/api| KONG["Kong :48000"]
    KONG --> BE["Backend :48080<br/>Spring Boot 4.2, modular monolith"]
    BE --> DB[("PostgreSQL")]
    BE --> OBJ[("Object storage")]
    BE -.->|opt-in| REL["zama-relayer"]
    BE --> EVM["EVM chains"]
    BE --> OTHER["Solana, Starknet, Stellar, Canton"]
```

## Development

[CONTRIBUTING.md](CONTRIBUTING.md) has the setup. In short:

```bash
(cd backend && ./mvnw verify)                  # JDK 25; integration tests need Docker
(cd contracts && npm ci && forge test)         # after `git submodule update --init` for contracts/lib/*
(cd frontend-operator && npm ci && npm start)  # :44200 (stop the container first); same for frontend-customer
(cd contracts/cairo && scarb build && snforge test)
(cd contracts/soroban && cargo test)
(cd daml && dpm build && (cd test && dpm test))
docker build --build-arg ALLOW_MISSING_CHAINCACHE_DOCS=1 -f docs/Dockerfile -t registerwerk-docs:local .
```

Network tests against local chains in containers are opt-in:
`STARKNET_DEVNET_IT=true STELLAR_QUICKSTART_IT=true CANTON_SANDBOX_IT=true ./mvnw verify`.

### Layout

| Path | Contents |
|---|---|
| `backend/` | The API: Spring Boot 4.2 on JDK 25, Spring Modulith modules ([module reference](docs/platform/modules.md)) |
| `frontend-operator/`, `frontend-customer/`, `frontend-shared/` | The two Angular 22 portals and their shared library |
| `contracts/` | Solidity (Foundry); `contracts/cairo` for Starknet, `contracts/soroban` for Stellar |
| `daml/` | The Canton registry and bond templates |
| `indexer/` | EVM subgraph and local chain setups for the indexers |
| `zama-relayer/` | Sidecar for confidential tokens (`@zama-fhe/sdk`) |
| `gateway/`, `deploy/`, `monitoring/` | Kong configuration, Helm charts, alert rules |
| `docs/` | The documentation site (MkDocs Material) |

## Documentation

The documentation server has guides for [customers](docs/customer/index.md) and
[operators](docs/operator/index.md), the [legal frameworks](docs/legal/index.md) and
[compliance components](docs/compliance/index.md), and [platform internals](docs/platform/index.md). Useful
starting points: the [walkthrough](docs/intro/walkthrough.md), the [architecture](docs/intro/architecture.md),
the [API](docs/platform/api.md) and its [route index](docs/platform/api-routes.md), and
[environment settings](docs/operator/configuration/environment.md). The [changelog](CHANGELOG.md) lists what
changed; the [release checklist](docs/platform/releasing.md) says what a release must pass.

## Security

Report vulnerabilities privately, as [SECURITY.md](SECURITY.md) describes. The project has not had an external
security audit.

## License

[MIT](LICENSE), Copyright (c) 2026 makibytes, **except** the smart contracts that build on the ERC-3643 (T-REX)
and ONCHAINID reference implementations: those are **GPL-3.0**, as their file headers say. The Zama libraries used
for confidential tokens are under BSD-3-Clause-Clear, which grants **no patent rights**. Details:
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) and [licensing](docs/platform/licensing.md).
