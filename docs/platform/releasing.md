---
title: Release checklist
description: The steps and checks before a Registerwerk release is tagged.
---

# Release checklist

A release is a tagged, tested state of the reference implementation. It is **not** a statement of production
readiness or legal compliance; [known limitations](known-limitations.md) stay part of every release.

## 1. Prepare

- Release from `develop`; merge it into `main` through a pull request once CI is green.
- Set the version in `backend/pom.xml` and in the portals' `package.json`.
- In `CHANGELOG.md`, move **Unreleased** to the version and date.
- Review [known limitations](known-limitations.md) and `SECURITY-EXCEPTIONS.md`.

## 2. Test everything, including the network tests

```bash
(cd backend && STARKNET_DEVNET_IT=true STELLAR_QUICKSTART_IT=true CANTON_SANDBOX_IT=true ./mvnw clean verify)
(cd contracts && forge test)
(cd contracts/cairo && scarb build && snforge test)
(cd contracts/soroban && cargo test)
(cd daml && dpm build && (cd test && dpm test))
```

Also run the portal and relayer tests as [CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md)
lists them. The Solana test-validator test runs in CI only.

## 3. Prove the public quick start

Use a **fresh clone**, no submodules, an unchanged copy of `.env.example.test` and no Chaincache image:

```bash
git clone https://github.com/makibytes/registerwerk.git release-check && cd release-check
cp .env.example.test .env
docker compose up -d --build --wait
cd docs && npm ci && DEFAULT_ADMIN_PASSWORD=changeme npm run test:frontends && npm run test:browser
```

!!! warning "Fresh data"
    `docker compose down -v` deletes the demo volumes. Never run it against a stack that holds data you need.

## 4. Re-record the walkthrough

On a freshly seeded stack:

```bash
cd docs && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```

Look at every screenshot and watch the video before you commit `docs/assets/walkthrough/`: the recording fails on
browser errors, but only a person notices a wrong or misleading screen.

## 5. Licences and secrets

```bash
node scripts/check-dependency-licenses.mjs
(cd backend && ./mvnw org.codehaus.mojo:license-maven-plugin:2.7.0:add-third-party \
  -Dlicense.includedScopes=compile,runtime -Dlicense.excludedScopes=test,provided)
(cd contracts/soroban && cargo metadata --format-version 1 --locked > /dev/null)
```

Update the audit table and date in `THIRD-PARTY-NOTICES.md`. Scan the **whole history** for secrets with
gitleaks, as the secret-scanning workflow does. A finding in a public repository means the secret must be
rotated; removing the commit is not enough.

## 6. Claims and generated pages

```bash
node scripts/verify-claims.mjs
node scripts/gen-stepup-matrix.mjs --check
node scripts/verify-docs-parity.mjs
```

A maintainer reviews every change to `docs/claims/registry.json`. The release notes, the repository description
and the topics must not state or imply compliance, authorisation, certification or production readiness.

## 7. Repository settings and tag

- Private vulnerability reporting is enabled (**Settings → Code security**), as `SECURITY.md` relies on it.
- Tag `vX.Y.Z` on `main`, create the GitHub release with the changelog section, and mark every `0.x` release as a
  pre-release.
