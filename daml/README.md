# Daml package `registerwerk-registry`

Registerwerk's Canton model:

- `daml/Registerwerk/Registry/` — a registry implementing version 1 of the Canton Network Token Standard
  (CIP-0056): instrument rules with the transfer and allocation factories, holdings, holder eligibility,
  pending transfers and allocations. `docs/blockchains/canton.md` describes the rules it enforces.
- `daml/Registerwerk/Bond/` — fixed-rate, floating-rate and zero-coupon bond lifecycle templates. Their
  positions are holdings of the instrument with the same asset id.
- `dars/` — the token standard interface packages the registry implements, pinned by `SHA256SUMS`.
- `test/` — Daml Script tests, a separate package so the production DAR has no daml-script dependency.

## Build and test

The package is built with [dpm](https://github.com/digital-asset/dpm), which fetches the SDK pinned by
`sdk-version` in `daml.yaml` (3.7.4). The CI job `Daml (Canton) CI` runs the same commands.

```bash
cd daml
(cd dars && sha256sum --check --strict SHA256SUMS)
dpm install package   # the SDK from daml.yaml
dpm build             # -> .daml/dist/registerwerk-registry-1.0.0.dar (Daml-LF 2.1)

cd test               # depends on the DAR built above
dpm install package
dpm test
```

SDK 3.7.4 was the newest release when this was written, and the Canton Network `mainnet` channel was on
3.7.1. The DAR targets Daml-LF 2.1, like the token standard packages. Check `dpm version --all` and your
participant's version before you deploy.

`damlc` is shipped for x86-64 Linux and macOS only. On an Apple-silicon machine without Rosetta, run the
commands in a `linux/amd64` container with a JRE, as `CantonSandboxIT` does
(`backend/src/test/resources/canton-build/Dockerfile`).

## Backend encoding

The backend does not use generated Java bindings: `CantonRegistryModel` and `CantonBondService` encode the
template and choice arguments by hand. A change to a template argument therefore needs a matching change
there. `CantonSandboxIT` (`CANTON_SANDBOX_IT=true`) builds this package and runs every backend command on a
Canton sandbox.
