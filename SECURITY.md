# Security policy

Registerwerk is a reference implementation of an electronic-securities registry. It has not had an external
security audit, and nothing in this repository establishes production readiness.

## Report a vulnerability

Please report it **privately**:

1. Open the repository's **Security** tab and choose **Report a vulnerability** (GitHub private vulnerability
   reporting).
2. If that button is not offered, open an issue that only asks for a private contact. Do not put any detail of
   the vulnerability in it.

Include what you can: the affected component and commit, the preconditions, the steps to reproduce, and the
impact you expect. Please give us a reasonable time to fix the problem before you publish it. This is a
volunteer-run project: there is no response-time commitment and no bug bounty.

## Supported versions

There is no stable release yet. Fixes go into the current development line only.

## Scope

In scope: the backend, both web portals, the sidecar services, the smart contracts (Solidity, Cairo, Soroban and
Daml), the gateway configuration, the Compose files and the Helm charts.

Not a vulnerability:

- the demo's published passwords, authenticator secret, seed data and the Anvil development mnemonic. They exist
  only when `SEED_DEMO_DATA=true`, and production mode refuses to start with them;
- features listed under [known limitations](docs/platform/known-limitations.md) as not built or not verified,
  unless the product claims otherwise somewhere.

For a flaw in a third-party component, report it to that project first, and tell us if it affects Registerwerk.
[SECURITY-EXCEPTIONS.md](SECURITY-EXCEPTIONS.md) lists the dependency advisories that are knowingly accepted.

## Security design

See [platform security](docs/platform/security.md), [production mode](docs/operator/security/production-mode.md),
the [audit log](docs/platform/audit-log.md) and
[post-quantum cryptography](docs/platform/post-quantum.md).
