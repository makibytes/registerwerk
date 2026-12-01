# Contributing

Issues and pull requests are welcome. Report security problems privately, as [SECURITY.md](SECURITY.md)
describes. Working conventions for the code base (module boundaries, transactions, audit events, money and date
helpers, frontend patterns) are in [CLAUDE.md](CLAUDE.md).

## Set up

You need Docker with Compose. For work on a single part you also need its toolchain: JDK 25, Node 26, Foundry
(version pinned in `.github/actions/setup-foundry`), Scarb and Starknet Foundry
(`contracts/cairo/.tool-versions`), Rust with the Stellar CLI, or `dpm` for Daml.

```bash
git clone https://github.com/makibytes/registerwerk.git && cd registerwerk
cp .env.example.test .env && docker compose up -d --build     # the whole stack

# only for contract work:
git submodule update --init contracts/lib/forge-std contracts/lib/openzeppelin-contracts \
  contracts/lib/openzeppelin-contracts-upgradeable contracts/lib/erc3643 contracts/lib/onchain-id \
  contracts/lib/account-abstraction
(cd contracts && npm ci)
```

`docs/_chaincache` is a private submodule; leave it out.

## Test what you change

| Part | Command |
|---|---|
| Backend | `cd backend && ./mvnw verify` (unit and integration tests, coverage floors, module boundaries) |
| Portals | `cd frontend-operator && npm ci && npm run lint && npm test -- --watch=false` (same for `frontend-customer`) |
| Solidity | `cd contracts && forge test` |
| Cairo | `cd contracts/cairo && scarb build && snforge test` |
| Soroban | `cd contracts/soroban && cargo test` |
| Daml | `cd daml && dpm build && (cd test && dpm test)` |
| Relayer | `cd zama-relayer && npm ci && npm run lint && npm test` |
| Documentation | `docker build --build-arg ALLOW_MISSING_CHAINCACHE_DOCS=1 -f docs/Dockerfile -t registerwerk-docs:local .` |

After a change to the portals, the documentation UI, sign-in, routing or a user-facing workflow, also run the
browser checks against the running stack: `cd docs && npm run test:frontends && npm run test:browser`.

## Repository rules

- **Database.** Add a `V{n}__description.sql` migration; never edit a released one.
  `scripts/check-destructive-migrations.sh` rejects unguarded drops and truncates.
- **Documentation.** English is the source. `node scripts/verify-docs-parity.mjs` stops the German, French,
  Spanish and Italian pages from falling further behind in warnings and code blocks. When you change a warning or
  a command, update the translations too.
- **Generated pages.** After changing REST routes or step-up annotations, run
  `node scripts/gen-stepup-matrix.mjs`.
- **Claims.** Files used as evidence in `docs/claims/registry.json` are pinned by hash. After a final edit, run
  `node scripts/repin-claims.mjs --write --run`; a maintainer reviews the registry change.
- **Wording.** Do not state or imply legal compliance, authorisation, certification or production readiness. The
  claims check rejects such statements.

## Licence of contributions

Contributions are accepted under the licence of the file you change ("inbound = outbound"): **MIT** for the
project, **GPL-3.0** for the files that carry a `GPL-3.0` SPDX header. By contributing you confirm that you have
the right to submit your work under that licence.

- A new Solidity file that copies or extends ERC-3643 or ONCHAINID code carries the `GPL-3.0` header.
- If a new file imports GPL-3.0 code, add it to [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
- When you add a dependency, run `node scripts/check-dependency-licenses.mjs`, and for Maven or Cargo the report
  commands in the notices. Runtime dependencies that are available only under GPL, LGPL or AGPL are not accepted.
